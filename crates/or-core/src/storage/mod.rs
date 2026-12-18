use std::collections::HashSet;
use std::sync::Mutex;

use chrono::Utc;
use rusqlite::{Connection, OptionalExtension, params};
use uuid::Uuid;

use crate::domain::conversation::{ConversationSummary, MessageRecord, MessageRole};
use crate::domain::model::{ModelCapabilities, ModelFilter, ModelSpec, TokenPricing};
use crate::domain::skill::Skill;
use crate::domain::tool::WebSearchConfig;
use crate::error::{CoreError, CoreResult};

pub(crate) const DEFAULT_CONVERSATION_TITLE: &str = "新しいチャット";

/// Internal SQLite persistence boundary owning model catalog cache, skills, and conversation history.
/// OpenRouter API keys are intentionally excluded from SQLite and live in `SecretStore` (Android Keystore).
pub(crate) struct Storage {
    conn: Mutex<Connection>,
}

impl Storage {
    pub(crate) fn open(db_path: &str) -> CoreResult<Self> {
        let conn = if db_path == ":memory:" {
            Connection::open_in_memory()
        } else {
            Connection::open(db_path)
        }
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let storage = Self {
            conn: Mutex::new(conn),
        };
        storage.init_schema()?;
        storage.seed_default_models_if_empty()?;
        Ok(storage)
    }

    fn init_schema(&self) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        conn.execute_batch(
            "
            PRAGMA journal_mode = WAL;
            PRAGMA foreign_keys = ON;

            CREATE TABLE IF NOT EXISTS models (
                id TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                updated_at_ms INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS skills (
                id TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS conversations (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                model_id TEXT NOT NULL,
                active_skill_ids_json TEXT NOT NULL,
                web_search_json TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS messages (
                id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL REFERENCES conversations(id) ON DELETE CASCADE,
                seq INTEGER NOT NULL,
                payload_json TEXT NOT NULL,
                created_at_ms INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_messages_conv_seq ON messages(conversation_id, seq);
            ",
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;
        Ok(())
    }

    fn seed_default_models_if_empty(&self) -> CoreResult<()> {
        let count: i64 = {
            let conn = self.lock_conn()?;
            conn.query_row("SELECT COUNT(*) FROM models", [], |row| row.get(0))
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?
        };
        if count > 0 {
            return Ok(());
        }

        let starter_models = vec![
            ModelSpec {
                id: "openrouter/auto".to_owned(),
                name: "Auto Router (OpenRouter)".to_owned(),
                description: "プロンプトに応じて最適なモデルを自動選択します".to_owned(),
                context_length: 200_000,
                pricing: TokenPricing {
                    prompt_per_million_usd: 0.0,
                    completion_per_million_usd: 0.0,
                },
                capabilities: ModelCapabilities {
                    supports_tools: true,
                    supports_reasoning: true,
                    supports_vision: true,
                    supports_structured_outputs: true,
                },
                is_pinned: true,
            },
            ModelSpec {
                id: "anthropic/claude-sonnet-4.5".to_owned(),
                name: "Anthropic: Claude Sonnet 4.5".to_owned(),
                description: "コーディング・エージェント・ツール実行に強い汎用モデル".to_owned(),
                context_length: 200_000,
                pricing: TokenPricing {
                    prompt_per_million_usd: 3.0,
                    completion_per_million_usd: 15.0,
                },
                capabilities: ModelCapabilities {
                    supports_tools: true,
                    supports_reasoning: true,
                    supports_vision: true,
                    supports_structured_outputs: true,
                },
                is_pinned: true,
            },
            ModelSpec {
                id: "google/gemini-2.5-flash".to_owned(),
                name: "Google: Gemini 2.5 Flash".to_owned(),
                description: "高速・低コストなロングコンテキストモデル".to_owned(),
                context_length: 1_048_576,
                pricing: TokenPricing {
                    prompt_per_million_usd: 0.3,
                    completion_per_million_usd: 2.5,
                },
                capabilities: ModelCapabilities {
                    supports_tools: true,
                    supports_reasoning: true,
                    supports_vision: true,
                    supports_structured_outputs: true,
                },
                is_pinned: true,
            },
            ModelSpec {
                id: "deepseek/deepseek-r1".to_owned(),
                name: "DeepSeek: R1".to_owned(),
                description: "推論特化オープンウェイトモデル".to_owned(),
                context_length: 128_000,
                pricing: TokenPricing {
                    prompt_per_million_usd: 0.55,
                    completion_per_million_usd: 2.19,
                },
                capabilities: ModelCapabilities {
                    supports_tools: false,
                    supports_reasoning: true,
                    supports_vision: false,
                    supports_structured_outputs: false,
                },
                is_pinned: false,
            },
        ];

        self.upsert_models(&starter_models)?;
        for model in starter_models.iter().filter(|m| m.is_pinned) {
            self.set_model_pinned(&model.id, true)?;
        }
        Ok(())
    }

    fn lock_conn(&self) -> CoreResult<std::sync::MutexGuard<'_, Connection>> {
        self.conn.lock().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })
    }

    pub(crate) fn upsert_models(&self, models: &[ModelSpec]) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let pinned_ids: HashSet<String> = {
            let mut stmt = tx
                .prepare("SELECT id FROM models WHERE is_pinned = 1")
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            let rows = stmt
                .query_map([], |row| row.get::<_, String>(0))
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            rows.filter_map(Result::ok).collect()
        };

        let now = Utc::now().timestamp_millis();
        {
            let mut stmt = tx
                .prepare(
                    "INSERT INTO models (id, payload_json, is_pinned, updated_at_ms)
                     VALUES (?1, ?2, ?3, ?4)
                     ON CONFLICT(id) DO UPDATE SET
                        payload_json = excluded.payload_json,
                        is_pinned = models.is_pinned,
                        updated_at_ms = excluded.updated_at_ms",
                )
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;

            for model in models {
                let mut normalized = model.clone();
                normalized.is_pinned = pinned_ids.contains(&model.id) || model.is_pinned;
                let json = serde_json::to_string(&normalized).map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
                stmt.execute(params![
                    normalized.id,
                    json,
                    i32::from(normalized.is_pinned),
                    now
                ])
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            }
        }

        tx.commit().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })
    }

    pub(crate) fn query_models(&self, filter: &ModelFilter) -> CoreResult<Vec<ModelSpec>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn
            .prepare("SELECT payload_json, is_pinned FROM models ORDER BY is_pinned DESC, id ASC")
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let query_lower = filter
            .query
            .as_deref()
            .map(str::trim)
            .filter(|q| !q.is_empty())
            .map(str::to_lowercase);

        let rows = stmt
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, i32>(1)? != 0))
            })
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let mut results = Vec::new();
        for row in rows {
            let (json, is_pinned) = row.map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
            let mut spec: ModelSpec =
                serde_json::from_str(&json).map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            spec.is_pinned = is_pinned;

            if filter.pinned_only && !spec.is_pinned {
                continue;
            }
            if filter.require_tools && !spec.capabilities.supports_tools {
                continue;
            }
            if filter.require_reasoning && !spec.capabilities.supports_reasoning {
                continue;
            }
            if filter.require_vision && !spec.capabilities.supports_vision {
                continue;
            }
            if let Some(q) = &query_lower {
                let matches = spec.id.to_lowercase().contains(q)
                    || spec.name.to_lowercase().contains(q)
                    || spec.description.to_lowercase().contains(q);
                if !matches {
                    continue;
                }
            }
            results.push(spec);
        }

        Ok(results)
    }

    pub(crate) fn get_model(&self, model_id: &str) -> CoreResult<Option<ModelSpec>> {
        let conn = self.lock_conn()?;
        let row: Option<(String, i32)> = conn
            .query_row(
                "SELECT payload_json, is_pinned FROM models WHERE id = ?1",
                params![model_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        match row {
            Some((json, pinned)) => {
                let mut spec: ModelSpec =
                    serde_json::from_str(&json).map_err(|e| CoreError::Storage {
                        reason: e.to_string(),
                    })?;
                spec.is_pinned = pinned != 0;
                Ok(Some(spec))
            }
            None => Ok(None),
        }
    }

    pub(crate) fn set_model_pinned(&self, model_id: &str, pinned: bool) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        let updated = conn
            .execute(
                "UPDATE models SET is_pinned = ?1 WHERE id = ?2",
                params![i32::from(pinned), model_id],
            )
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
        if updated == 0 {
            return Err(CoreError::ModelNotFound {
                model_id: model_id.to_owned(),
            });
        }
        Ok(())
    }

    pub(crate) fn upsert_skill(&self, skill: &Skill) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        let json = serde_json::to_string(skill).map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;
        let now = Utc::now().timestamp_millis();
        conn.execute(
            "INSERT INTO skills (id, payload_json, updated_at_ms)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(id) DO UPDATE SET
                payload_json = excluded.payload_json,
                updated_at_ms = excluded.updated_at_ms",
            params![skill.id, json, now],
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;
        Ok(())
    }

    pub(crate) fn list_skills(&self) -> CoreResult<Vec<Skill>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn
            .prepare("SELECT payload_json FROM skills ORDER BY id ASC")
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
        let rows = stmt
            .query_map([], |row| row.get::<_, String>(0))
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let mut skills = Vec::new();
        for row in rows {
            let json = row.map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
            let skill: Skill = serde_json::from_str(&json).map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
            skills.push(skill);
        }
        skills.sort_by(|a, b| a.name.cmp(&b.name));
        Ok(skills)
    }

    pub(crate) fn get_skills_by_ids(&self, ids: &[String]) -> CoreResult<Vec<Skill>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let all = self.list_skills()?;
        let mut ordered = Vec::with_capacity(ids.len());
        for wanted in ids {
            if let Some(found) = all.iter().find(|s| &s.id == wanted) {
                ordered.push(found.clone());
            }
        }
        Ok(ordered)
    }

    pub(crate) fn delete_skill(&self, skill_id: &str) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let deleted = tx
            .execute("DELETE FROM skills WHERE id = ?1", params![skill_id])
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
        if deleted == 0 {
            return Err(CoreError::SkillNotFound {
                skill_id: skill_id.to_owned(),
            });
        }

        // Prune deleted skill id from all conversations' active_skill_ids_json.
        let conv_rows: Vec<(String, String)> = {
            let mut stmt = tx
                .prepare("SELECT id, active_skill_ids_json FROM conversations")
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            let mapped = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))
                .map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            mapped.filter_map(Result::ok).collect()
        };

        for (conv_id, active_json) in conv_rows {
            if let Ok(mut active_ids) = serde_json::from_str::<Vec<String>>(&active_json) {
                let before = active_ids.len();
                active_ids.retain(|id| id != skill_id);
                if active_ids.len() != before {
                    let updated_json =
                        serde_json::to_string(&active_ids).map_err(|e| CoreError::Storage {
                            reason: e.to_string(),
                        })?;
                    tx.execute(
                        "UPDATE conversations SET active_skill_ids_json = ?1 WHERE id = ?2",
                        params![updated_json, conv_id],
                    )
                    .map_err(|e| CoreError::Storage {
                        reason: e.to_string(),
                    })?;
                }
            }
        }

        tx.commit().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })
    }

    /// Removes preset skills by ID (ignoring IDs that are not installed) and prunes them from conversations.
    pub(crate) fn purge_skills(&self, skill_ids: &[&str]) -> CoreResult<()> {
        for skill_id in skill_ids {
            match self.delete_skill(skill_id) {
                Ok(()) | Err(CoreError::SkillNotFound { .. }) => {}
                Err(err) => return Err(err),
            }
        }
        Ok(())
    }

    pub(crate) fn list_conversations(&self) -> CoreResult<Vec<ConversationSummary>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn
            .prepare(
                "SELECT id, title, model_id, active_skill_ids_json, web_search_json, updated_at_ms
                 FROM conversations
                 ORDER BY updated_at_ms DESC",
            )
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let rows = stmt
            .query_map([], Self::decode_conversation_row)
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let mut list = Vec::new();
        for row in rows {
            list.push(row.map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?);
        }
        Ok(list)
    }

    pub(crate) fn load_conversation_meta(
        &self,
        conversation_id: &str,
    ) -> CoreResult<ConversationSummary> {
        let conn = self.lock_conn()?;
        conn.query_row(
            "SELECT id, title, model_id, active_skill_ids_json, web_search_json, updated_at_ms
             FROM conversations
             WHERE id = ?1",
            params![conversation_id],
            Self::decode_conversation_row,
        )
        .optional()
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?
        .ok_or_else(|| CoreError::ConversationNotFound {
            conversation_id: conversation_id.to_owned(),
        })
    }

    fn decode_conversation_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<ConversationSummary> {
        let id: String = row.get(0)?;
        let title: String = row.get(1)?;
        let model_id: String = row.get(2)?;
        let skills_json: String = row.get(3)?;
        let web_json: String = row.get(4)?;
        let updated_at_unix_ms: i64 = row.get(5)?;

        let active_skill_ids: Vec<String> = serde_json::from_str(&skills_json).unwrap_or_default();
        let web_search: WebSearchConfig = serde_json::from_str(&web_json).unwrap_or_default();

        Ok(ConversationSummary {
            id,
            title,
            model_id,
            active_skill_ids,
            web_search,
            updated_at_unix_ms,
        })
    }

    pub(crate) fn create_conversation(
        &self,
        model_id: &str,
        active_skill_ids: &[String],
        web_search: WebSearchConfig,
    ) -> CoreResult<ConversationSummary> {
        let conn = self.lock_conn()?;
        let id = Uuid::new_v4().to_string();
        let now = Utc::now().timestamp_millis();
        let skills_json =
            serde_json::to_string(active_skill_ids).map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
        let web_json = serde_json::to_string(&web_search).map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        conn.execute(
            "INSERT INTO conversations (id, title, model_id, active_skill_ids_json, web_search_json, updated_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
            params![
                id,
                DEFAULT_CONVERSATION_TITLE,
                model_id,
                skills_json,
                web_json,
                now
            ],
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        Ok(ConversationSummary {
            id,
            title: DEFAULT_CONVERSATION_TITLE.to_owned(),
            model_id: model_id.to_owned(),
            active_skill_ids: active_skill_ids.to_vec(),
            web_search,
            updated_at_unix_ms: now,
        })
    }

    pub(crate) fn delete_conversation(&self, conversation_id: &str) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        let deleted = conn
            .execute(
                "DELETE FROM conversations WHERE id = ?1",
                params![conversation_id],
            )
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
        if deleted == 0 {
            return Err(CoreError::ConversationNotFound {
                conversation_id: conversation_id.to_owned(),
            });
        }
        Ok(())
    }

    pub(crate) fn update_conversation_config(
        &self,
        conversation_id: &str,
        model_id: Option<&str>,
        active_skill_ids: Option<&[String]>,
        web_search: Option<WebSearchConfig>,
    ) -> CoreResult<ConversationSummary> {
        let current = self.load_conversation_meta(conversation_id)?;
        let next_model = model_id.unwrap_or(&current.model_id);
        let next_skills = active_skill_ids.unwrap_or(&current.active_skill_ids);
        let next_web = web_search.unwrap_or(current.web_search);
        let now = Utc::now().timestamp_millis();

        let skills_json = serde_json::to_string(next_skills).map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;
        let web_json = serde_json::to_string(&next_web).map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let conn = self.lock_conn()?;
        conn.execute(
            "UPDATE conversations
             SET model_id = ?1, active_skill_ids_json = ?2, web_search_json = ?3, updated_at_ms = ?4
             WHERE id = ?5",
            params![next_model, skills_json, web_json, now, conversation_id],
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        Ok(ConversationSummary {
            id: current.id,
            title: current.title,
            model_id: next_model.to_owned(),
            active_skill_ids: next_skills.to_vec(),
            web_search: next_web,
            updated_at_unix_ms: now,
        })
    }

    pub(crate) fn load_messages(&self, conversation_id: &str) -> CoreResult<Vec<MessageRecord>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn
            .prepare(
                "SELECT payload_json
                 FROM messages
                 WHERE conversation_id = ?1
                 ORDER BY seq ASC",
            )
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let rows = stmt
            .query_map(params![conversation_id], |r| r.get::<_, String>(0))
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let mut messages = Vec::new();
        for row in rows {
            let json = row.map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;
            let msg: MessageRecord =
                serde_json::from_str(&json).map_err(|e| CoreError::Storage {
                    reason: e.to_string(),
                })?;
            messages.push(msg);
        }
        Ok(messages)
    }

    pub(crate) fn append_message(
        &self,
        conversation_id: &str,
        message: &MessageRecord,
    ) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let current_title: String = tx
            .query_row(
                "SELECT title FROM conversations WHERE id = ?1",
                params![conversation_id],
                |r| r.get(0),
            )
            .optional()
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?
            .ok_or_else(|| CoreError::ConversationNotFound {
                conversation_id: conversation_id.to_owned(),
            })?;

        let next_seq: i64 = tx
            .query_row(
                "SELECT COALESCE(MAX(seq), 0) + 1 FROM messages WHERE conversation_id = ?1",
                params![conversation_id],
                |r| r.get(0),
            )
            .map_err(|e| CoreError::Storage {
                reason: e.to_string(),
            })?;

        let json = serde_json::to_string(message).map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        tx.execute(
            "INSERT INTO messages (id, conversation_id, seq, payload_json, created_at_ms)
             VALUES (?1, ?2, ?3, ?4, ?5)",
            params![
                message.id,
                conversation_id,
                next_seq,
                json,
                message.created_at_unix_ms
            ],
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        let new_title = if current_title == DEFAULT_CONVERSATION_TITLE
            && message.role == MessageRole::User
        {
            derive_title_from_prompt(&message.content)
        } else {
            current_title
        };

        let now = Utc::now().timestamp_millis().max(message.created_at_unix_ms);
        tx.execute(
            "UPDATE conversations SET title = ?1, updated_at_ms = ?2 WHERE id = ?3",
            params![new_title, now, conversation_id],
        )
        .map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })?;

        tx.commit().map_err(|e| CoreError::Storage {
            reason: e.to_string(),
        })
    }
}

fn derive_title_from_prompt(prompt: &str) -> String {
    let first_line = prompt
        .lines()
        .map(str::trim)
        .find(|l| !l.is_empty())
        .unwrap_or(DEFAULT_CONVERSATION_TITLE);
    let mut chars = first_line.chars();
    let truncated: String = chars.by_ref().take(32).collect();
    if chars.next().is_some() {
        format!("{truncated}…")
    } else {
        truncated
    }
}
