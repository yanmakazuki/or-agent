use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use chrono::Utc;
use rusqlite::{Connection, OptionalExtension, Transaction, params, params_from_iter};
use uuid::Uuid;

use crate::domain::conversation::{ConversationSummary, MessageRecord, MessageRole};
use crate::domain::memory::{MAX_MEMORIES, MemoryItem, validate_memory_input};
use crate::domain::model::{
    DEFAULT_MODEL_ID, ModelCapabilities, ModelFilter, ModelSpec, TokenPricing,
};
use crate::domain::skill::Skill;
use crate::domain::tool::WebSearchConfig;
use crate::error::{CoreError, CoreResult};

pub(crate) const DEFAULT_CONVERSATION_TITLE: &str = "新しいチャット";

impl From<rusqlite::Error> for CoreError {
    fn from(error: rusqlite::Error) -> Self {
        CoreError::Storage {
            reason: error.to_string(),
        }
    }
}

fn storage_err(error: impl std::fmt::Display) -> CoreError {
    CoreError::Storage {
        reason: error.to_string(),
    }
}

fn sql_placeholders(count: usize) -> String {
    (1..=count)
        .map(|index| format!("?{index}"))
        .collect::<Vec<_>>()
        .join(", ")
}

fn collect_json_rows<T, F>(rows: rusqlite::MappedRows<'_, F>) -> CoreResult<Vec<T>>
where
    T: serde::de::DeserializeOwned,
    F: FnMut(&rusqlite::Row<'_>) -> rusqlite::Result<String>,
{
    let mut items = Vec::new();
    for row in rows {
        let json = row?;
        items.push(serde_json::from_str(&json).map_err(storage_err)?);
    }
    Ok(items)
}

/// Internal SQLite persistence boundary owning model catalog cache, skills, and conversation history.
/// OpenRouter API keys are intentionally excluded from SQLite and live in `SecretStore` (Android Keystore).
pub(crate) struct Storage {
    conn: Mutex<Connection>,
}

impl Storage {
    pub(crate) fn open(db_path: &str) -> CoreResult<Self> {
        let conn = if db_path == ":memory:" {
            Connection::open_in_memory()?
        } else {
            Connection::open(db_path)?
        };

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

            CREATE TABLE IF NOT EXISTS memories (
                id TEXT PRIMARY KEY,
                key TEXT NOT NULL DEFAULT '',
                content TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_memories_updated ON memories(updated_at_ms DESC);
            ",
        )?;
        Ok(())
    }

    fn seed_default_models_if_empty(&self) -> CoreResult<()> {
        let count: i64 = {
            let conn = self.lock_conn()?;
            conn.query_row("SELECT COUNT(*) FROM models", [], |row| row.get(0))?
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
                created_at_unix_sec: 0,
                is_pinned: true,
            },
            ModelSpec {
                id: DEFAULT_MODEL_ID.to_owned(),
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
                created_at_unix_sec: 1_759_104_000,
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
                created_at_unix_sec: 1_744_848_000,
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
                created_at_unix_sec: 1_737_331_200,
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
        self.conn.lock().map_err(storage_err)
    }

    pub(crate) fn upsert_models(&self, models: &[ModelSpec]) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;

        let pinned_ids: HashSet<String> = {
            let mut stmt = tx.prepare("SELECT id FROM models WHERE is_pinned = 1")?;
            let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
            rows.filter_map(Result::ok).collect()
        };

        let now = Utc::now().timestamp_millis();
        {
            let mut stmt = tx.prepare(
                "INSERT INTO models (id, payload_json, is_pinned, updated_at_ms)
                 VALUES (?1, ?2, ?3, ?4)
                 ON CONFLICT(id) DO UPDATE SET
                    payload_json = excluded.payload_json,
                    is_pinned = models.is_pinned,
                    updated_at_ms = excluded.updated_at_ms",
            )?;

            for model in models {
                let mut normalized = model.clone();
                normalized.is_pinned = pinned_ids.contains(&model.id) || model.is_pinned;
                let json = serde_json::to_string(&normalized).map_err(storage_err)?;
                stmt.execute(params![
                    normalized.id,
                    json,
                    i32::from(normalized.is_pinned),
                    now
                ])?;
            }
        }

        tx.commit()?;
        Ok(())
    }

    pub(crate) fn query_models(&self, filter: &ModelFilter) -> CoreResult<Vec<ModelSpec>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare("SELECT payload_json, is_pinned FROM models")?;

        let query_terms: Vec<String> = filter
            .query
            .as_deref()
            .map(|q| q.split_whitespace().map(str::to_lowercase).collect())
            .unwrap_or_default();

        let rows = stmt.query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, i32>(1)? != 0))
        })?;

        let mut results = Vec::new();
        for row in rows {
            let (json, is_pinned) = row?;
            let mut spec: ModelSpec = serde_json::from_str(&json).map_err(storage_err)?;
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
            if !query_terms.is_empty() {
                let id_lower = spec.id.to_lowercase();
                let name_lower = spec.name.to_lowercase();
                let mut desc_lower: Option<String> = None;
                let matches = query_terms.iter().all(|term| {
                    if id_lower.contains(term) || name_lower.contains(term) {
                        return true;
                    }
                    desc_lower
                        .get_or_insert_with(|| spec.description.to_lowercase())
                        .contains(term)
                });
                if !matches {
                    continue;
                }
            }
            results.push(spec);
        }

        // Order pinned models first, then newest release (`created_at_unix_sec` DESC), then ID ASC.
        results.sort_by(|a, b| {
            b.is_pinned
                .cmp(&a.is_pinned)
                .then_with(|| b.created_at_unix_sec.cmp(&a.created_at_unix_sec))
                .then_with(|| a.id.cmp(&b.id))
        });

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
            .optional()?;

        match row {
            Some((json, pinned)) => {
                let mut spec: ModelSpec = serde_json::from_str(&json).map_err(storage_err)?;
                spec.is_pinned = pinned != 0;
                Ok(Some(spec))
            }
            None => Ok(None),
        }
    }

    pub(crate) fn set_model_pinned(&self, model_id: &str, pinned: bool) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        let updated = conn.execute(
            "UPDATE models SET is_pinned = ?1 WHERE id = ?2",
            params![i32::from(pinned), model_id],
        )?;
        if updated == 0 {
            return Err(CoreError::ModelNotFound {
                model_id: model_id.to_owned(),
            });
        }
        Ok(())
    }

    pub(crate) fn upsert_skill(&self, skill: &Skill) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        let json = serde_json::to_string(skill).map_err(storage_err)?;
        let now = Utc::now().timestamp_millis();
        conn.execute(
            "INSERT INTO skills (id, payload_json, updated_at_ms)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(id) DO UPDATE SET
                payload_json = excluded.payload_json,
                updated_at_ms = excluded.updated_at_ms",
            params![skill.id, json, now],
        )?;
        Ok(())
    }

    pub(crate) fn list_skills(&self) -> CoreResult<Vec<Skill>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare("SELECT payload_json FROM skills ORDER BY id ASC")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;

        let mut skills: Vec<Skill> = collect_json_rows(rows)?;
        skills.sort_by(|a, b| a.name.cmp(&b.name));
        Ok(skills)
    }

    pub(crate) fn get_skills_by_ids(&self, ids: &[String]) -> CoreResult<Vec<Skill>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let conn = self.lock_conn()?;
        let sql = format!(
            "SELECT payload_json FROM skills WHERE id IN ({})",
            sql_placeholders(ids.len())
        );
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params_from_iter(ids.iter().map(String::as_str)), |row| {
            row.get::<_, String>(0)
        })?;

        let mut by_id = HashMap::with_capacity(ids.len());
        for row in rows {
            let json = row?;
            let skill: Skill = serde_json::from_str(&json).map_err(storage_err)?;
            by_id.insert(skill.id.clone(), skill);
        }
        Ok(ids
            .iter()
            .filter_map(|id| by_id.get(id).cloned())
            .collect())
    }

    pub(crate) fn delete_skill(&self, skill_id: &str) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;

        let deleted = tx.execute("DELETE FROM skills WHERE id = ?1", params![skill_id])?;
        if deleted == 0 {
            return Err(CoreError::SkillNotFound {
                skill_id: skill_id.to_owned(),
            });
        }

        let removed: HashSet<&str> = HashSet::from([skill_id]);
        Self::prune_removed_skill_ids(&tx, &removed)?;
        tx.commit()?;
        Ok(())
    }

    /// Removes preset skills by ID (ignoring IDs that are not installed) and prunes them from conversations.
    pub(crate) fn purge_skills(&self, skill_ids: &[&str]) -> CoreResult<()> {
        if skill_ids.is_empty() {
            return Ok(());
        }
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let sql = format!(
            "DELETE FROM skills WHERE id IN ({})",
            sql_placeholders(skill_ids.len())
        );
        tx.execute(&sql, params_from_iter(skill_ids.iter().copied()))?;
        let removed: HashSet<&str> = skill_ids.iter().copied().collect();
        Self::prune_removed_skill_ids(&tx, &removed)?;
        tx.commit()?;
        Ok(())
    }

    fn prune_removed_skill_ids(
        tx: &Transaction<'_>,
        removed_ids: &HashSet<&str>,
    ) -> CoreResult<()> {
        let conv_rows: Vec<(String, String)> = {
            let mut stmt = tx.prepare("SELECT id, active_skill_ids_json FROM conversations")?;
            let mapped = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
            mapped.collect::<rusqlite::Result<Vec<_>>>()?
        };

        for (conv_id, active_json) in conv_rows {
            if let Ok(mut active_ids) = serde_json::from_str::<Vec<String>>(&active_json) {
                let before = active_ids.len();
                active_ids.retain(|id| !removed_ids.contains(id.as_str()));
                if active_ids.len() != before {
                    let updated_json = serde_json::to_string(&active_ids).map_err(storage_err)?;
                    tx.execute(
                        "UPDATE conversations SET active_skill_ids_json = ?1 WHERE id = ?2",
                        params![updated_json, conv_id],
                    )?;
                }
            }
        }
        Ok(())
    }

    pub(crate) fn list_conversations(&self) -> CoreResult<Vec<ConversationSummary>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, title, model_id, active_skill_ids_json, web_search_json, updated_at_ms
             FROM conversations
             ORDER BY updated_at_ms DESC",
        )?;

        let rows = stmt.query_map([], Self::decode_conversation_row)?;

        let mut list = Vec::new();
        for row in rows {
            list.push(row?);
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
        .optional()?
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
        let skills_json = serde_json::to_string(active_skill_ids).map_err(storage_err)?;
        let web_json = serde_json::to_string(&web_search).map_err(storage_err)?;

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
        )?;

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
        let deleted = conn.execute(
            "DELETE FROM conversations WHERE id = ?1",
            params![conversation_id],
        )?;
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
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;
        let current = tx
            .query_row(
                "SELECT id, title, model_id, active_skill_ids_json, web_search_json, updated_at_ms
                 FROM conversations
                 WHERE id = ?1",
                params![conversation_id],
                Self::decode_conversation_row,
            )
            .optional()?
            .ok_or_else(|| CoreError::ConversationNotFound {
                conversation_id: conversation_id.to_owned(),
            })?;
        let next_model = model_id
            .map(str::to_owned)
            .unwrap_or_else(|| current.model_id.clone());
        let next_skills = active_skill_ids
            .map(<[String]>::to_vec)
            .unwrap_or_else(|| current.active_skill_ids.clone());
        let next_web = web_search.unwrap_or(current.web_search);
        let now = Utc::now().timestamp_millis();

        let skills_json = serde_json::to_string(&next_skills).map_err(storage_err)?;
        let web_json = serde_json::to_string(&next_web).map_err(storage_err)?;

        tx.execute(
            "UPDATE conversations
             SET model_id = ?1, active_skill_ids_json = ?2, web_search_json = ?3, updated_at_ms = ?4
             WHERE id = ?5",
            params![&next_model, &skills_json, &web_json, now, conversation_id],
        )?;
        tx.commit()?;

        Ok(ConversationSummary {
            id: current.id,
            title: current.title,
            model_id: next_model,
            active_skill_ids: next_skills,
            web_search: next_web,
            updated_at_unix_ms: now,
        })
    }

    pub(crate) fn load_messages(&self, conversation_id: &str) -> CoreResult<Vec<MessageRecord>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT payload_json
             FROM messages
             WHERE conversation_id = ?1
             ORDER BY seq ASC",
        )?;

        let rows = stmt.query_map(params![conversation_id], |r| r.get::<_, String>(0))?;
        collect_json_rows(rows)
    }

    pub(crate) fn append_message(
        &self,
        conversation_id: &str,
        message: &MessageRecord,
    ) -> CoreResult<()> {
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;

        let current_title: String = tx
            .query_row(
                "SELECT title FROM conversations WHERE id = ?1",
                params![conversation_id],
                |r| r.get(0),
            )
            .optional()?
            .ok_or_else(|| CoreError::ConversationNotFound {
                conversation_id: conversation_id.to_owned(),
            })?;

        let next_seq: i64 = tx.query_row(
            "SELECT COALESCE(MAX(seq), 0) + 1 FROM messages WHERE conversation_id = ?1",
            params![conversation_id],
            |r| r.get(0),
        )?;

        let json = serde_json::to_string(message).map_err(storage_err)?;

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
        )?;

        let new_title = if current_title == DEFAULT_CONVERSATION_TITLE
            && message.role == MessageRole::User
        {
            if message.content.trim().is_empty() && !message.images.is_empty() {
                "画像チャット".to_owned()
            } else {
                derive_title_from_prompt(&message.content)
            }
        } else {
            current_title
        };

        let now = Utc::now().timestamp_millis().max(message.created_at_unix_ms);
        tx.execute(
            "UPDATE conversations SET title = ?1, updated_at_ms = ?2 WHERE id = ?3",
            params![new_title, now, conversation_id],
        )?;

        tx.commit()?;
        Ok(())
    }

    pub(crate) fn list_memories(&self) -> CoreResult<Vec<MemoryItem>> {
        let conn = self.lock_conn()?;
        let mut stmt = conn.prepare(
            "SELECT id, key, content, updated_at_ms
             FROM memories
             ORDER BY updated_at_ms DESC, id ASC",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(MemoryItem {
                id: row.get(0)?,
                key: row.get(1)?,
                content: row.get(2)?,
                updated_at_unix_ms: row.get(3)?,
            })
        })?;

        let mut memories = Vec::new();
        for row in rows {
            memories.push(row?);
        }
        Ok(memories)
    }

    pub(crate) fn upsert_memory(
        &self,
        id: Option<&str>,
        key: &str,
        content: &str,
    ) -> CoreResult<MemoryItem> {
        let (normalized_key, normalized_content) = validate_memory_input(key, content)?;
        let now = Utc::now().timestamp_millis();
        let mut conn = self.lock_conn()?;
        let tx = conn.transaction()?;

        let existing_id: Option<String> = match id.map(str::trim).filter(|s| !s.is_empty()) {
            Some(existing_id) => tx
                .query_row(
                    "SELECT id FROM memories WHERE id = ?1",
                    params![existing_id],
                    |row| row.get(0),
                )
                .optional()?,
            None => None,
        };

        let target_id = match existing_id {
            Some(existing_id) => Some(existing_id),
            None if !normalized_key.is_empty() => tx
                .query_row(
                    "SELECT id FROM memories
                     WHERE LOWER(key) = LOWER(?1)
                     ORDER BY updated_at_ms DESC, id ASC
                     LIMIT 1",
                    params![normalized_key],
                    |row| row.get::<_, String>(0),
                )
                .optional()?,
            None => None,
        };

        let item = if let Some(target_id) = target_id {
            tx.execute(
                "UPDATE memories
                 SET key = ?1, content = ?2, updated_at_ms = ?3
                 WHERE id = ?4",
                params![normalized_key, normalized_content, now, target_id],
            )?;
            MemoryItem {
                id: target_id,
                key: normalized_key,
                content: normalized_content,
                updated_at_unix_ms: now,
            }
        } else {
            let count: i64 = tx.query_row("SELECT COUNT(*) FROM memories", [], |row| row.get(0))?;
            if count as usize >= MAX_MEMORIES {
                return Err(CoreError::InvalidMemory {
                    reason: format!(
                        "memory limit ({MAX_MEMORIES}) reached; delete old memories first"
                    ),
                });
            }
            let new_id = Uuid::new_v4().to_string();
            tx.execute(
                "INSERT INTO memories (id, key, content, updated_at_ms)
                 VALUES (?1, ?2, ?3, ?4)",
                params![new_id, normalized_key, normalized_content, now],
            )?;
            MemoryItem {
                id: new_id,
                key: normalized_key,
                content: normalized_content,
                updated_at_unix_ms: now,
            }
        };

        tx.commit()?;
        Ok(item)
    }

    pub(crate) fn delete_memory(&self, id_or_key: &str) -> CoreResult<()> {
        let needle = id_or_key.trim();
        if needle.is_empty() {
            return Err(CoreError::MemoryNotFound {
                id_or_key: id_or_key.to_owned(),
            });
        }
        let conn = self.lock_conn()?;
        let deleted = conn.execute(
            "DELETE FROM memories
             WHERE id = ?1 OR LOWER(key) = LOWER(?1)",
            params![needle],
        )?;
        if deleted == 0 {
            return Err(CoreError::MemoryNotFound {
                id_or_key: needle.to_owned(),
            });
        }
        Ok(())
    }

    pub(crate) fn clear_memories(&self) -> CoreResult<()> {
        let conn = self.lock_conn()?;
        conn.execute("DELETE FROM memories", [])?;
        Ok(())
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

#[cfg(test)]
mod tests {
    use super::*;
    use crate::domain::skill::{SkillSource, parse_skill_markdown};

    fn make_skill(id: &str, name: &str) -> Skill {
        parse_skill_markdown(
            &format!("---\nid: {id}\nname: {name}\ndescription: desc\n---\nBody"),
            SkillSource::UserImported,
        )
        .unwrap()
    }

    #[test]
    fn get_skills_by_ids_preserves_order_and_ignores_missing() {
        let storage = Storage::open(":memory:").unwrap();
        for (id, name) in [("a", "Alpha"), ("b", "Beta"), ("c", "Gamma")] {
            storage.upsert_skill(&make_skill(id, name)).unwrap();
        }
        let ordered = storage
            .get_skills_by_ids(&["c".into(), "missing".into(), "a".into()])
            .unwrap();
        let ids: Vec<&str> = ordered.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, vec!["c", "a"]);
    }

    #[test]
    fn purge_skills_deletes_and_prunes_conversations() {
        let storage = Storage::open(":memory:").unwrap();
        for (id, name) in [("a", "Alpha"), ("b", "Beta"), ("c", "Gamma")] {
            storage.upsert_skill(&make_skill(id, name)).unwrap();
        }
        let conv = storage
            .create_conversation(
                "openrouter/auto",
                &["a".into(), "b".into(), "c".into()],
                WebSearchConfig::default(),
            )
            .unwrap();

        storage.purge_skills(&["a", "c", "not-installed"]).unwrap();

        let remaining: Vec<String> = storage
            .list_skills()
            .unwrap()
            .into_iter()
            .map(|s| s.id)
            .collect();
        assert_eq!(remaining, vec!["b"]);
        let meta = storage.load_conversation_meta(&conv.id).unwrap();
        assert_eq!(meta.active_skill_ids, vec!["b"]);
    }

    fn make_model(id: &str, name: &str, created: i64, pinned: bool) -> ModelSpec {
        ModelSpec {
            id: id.to_owned(),
            name: name.to_owned(),
            description: String::new(),
            context_length: 128_000,
            pricing: TokenPricing {
                prompt_per_million_usd: 1.0,
                completion_per_million_usd: 2.0,
            },
            capabilities: ModelCapabilities::default(),
            created_at_unix_sec: created,
            is_pinned: pinned,
        }
    }

    #[test]
    fn query_models_sorts_pinned_then_release_date_desc() {
        let storage = Storage::open(":memory:").unwrap();
        storage
            .upsert_models(&[
                make_model("vendor/old", "Old Model", 1_700_000_000, false),
                make_model("vendor/newest", "Newest Model", 1_797_500_000, false),
                make_model("vendor/middle", "Middle Model", 1_760_000_000, false),
                make_model("vendor/pinned-old", "Pinned Old", 1_690_000_000, true),
            ])
            .unwrap();

        let filtered = storage
            .query_models(&ModelFilter {
                query: Some("vendor/".into()),
                ..ModelFilter::default()
            })
            .unwrap();
        let ids: Vec<&str> = filtered.iter().map(|m| m.id.as_str()).collect();
        assert_eq!(
            ids,
            vec![
                "vendor/pinned-old",
                "vendor/newest",
                "vendor/middle",
                "vendor/old",
            ]
        );
    }

    #[test]
    fn query_models_matches_each_word_partially_across_fields() {
        let storage = Storage::open(":memory:").unwrap();
        storage
            .upsert_models(&[
                make_model("anthropic/claude-sonnet-4.5", "Anthropic: Claude Sonnet 4.5", 10, false),
                make_model("google/gemini-2.5-flash", "Google: Gemini 2.5 Flash", 20, false),
                make_model("deepseek/deepseek-v4.1-flash-1214", "DeepSeek: DeepSeek V4.1 Flash", 30, false),
            ])
            .unwrap();

        // ASCII space-separated words matching non-contiguous parts
        let res1 = storage
            .query_models(&ModelFilter {
                query: Some("claude 4.5".into()),
                ..ModelFilter::default()
            })
            .unwrap();
        assert_eq!(res1.len(), 1);
        assert_eq!(res1[0].id, "anthropic/claude-sonnet-4.5");

        // Full-width Japanese space + reversed word order
        let res2 = storage
            .query_models(&ModelFilter {
                query: Some("flash\u{3000}v4".into()),
                ..ModelFilter::default()
            })
            .unwrap();
        assert_eq!(res2.len(), 1);
        assert_eq!(res2[0].id, "deepseek/deepseek-v4.1-flash-1214");
    }

    #[test]
    fn memories_upsert_by_key_deduplicates_and_update_by_id() {
        let storage = Storage::open(":memory:").unwrap();

        let first = storage
            .upsert_memory(None, "  Reply   Style ", "Use bullet points")
            .unwrap();
        assert_eq!(first.key, "reply_style");
        assert_eq!(first.content, "Use bullet points");

        let second = storage
            .upsert_memory(None, "REPLY_STYLE", "Use concise bullets")
            .unwrap();
        assert_eq!(second.id, first.id);
        assert_eq!(second.content, "Use concise bullets");
        assert_eq!(storage.list_memories().unwrap().len(), 1);

        let updated = storage
            .upsert_memory(Some(&first.id), "timezone", "JST")
            .unwrap();
        assert_eq!(updated.id, first.id);
        let list = storage.list_memories().unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].key, "timezone");
        assert_eq!(list[0].content, "JST");

        let unkeyed = storage
            .upsert_memory(Some(&first.id), "", "Still the same row")
            .unwrap();
        assert_eq!(unkeyed.id, first.id);
        assert_eq!(unkeyed.key, "");
        assert_eq!(storage.list_memories().unwrap().len(), 1);
    }

    #[test]
    fn unkeyed_notes_do_not_overwrite_each_other() {
        let storage = Storage::open(":memory:").unwrap();
        let a = storage.upsert_memory(None, "", "Note A").unwrap();
        let b = storage.upsert_memory(None, "", "Note B").unwrap();
        assert_ne!(a.id, b.id);
        assert_eq!(storage.list_memories().unwrap().len(), 2);
    }

    #[test]
    fn memories_delete_by_key_or_id_and_clear() {
        let storage = Storage::open(":memory:").unwrap();
        storage.upsert_memory(None, "timezone", "JST").unwrap();
        let by_id = storage
            .upsert_memory(None, "reply_style", "bullets")
            .unwrap();
        let unkeyed = storage.upsert_memory(None, "", "unkeyed").unwrap();

        storage.delete_memory(" TIMEZONE ").unwrap();
        storage.delete_memory(&by_id.id).unwrap();
        let remaining = storage.list_memories().unwrap();
        assert_eq!(remaining.len(), 1);
        assert_eq!(remaining[0].id, unkeyed.id);

        assert!(matches!(
            storage.delete_memory("missing"),
            Err(CoreError::MemoryNotFound { .. })
        ));
        assert!(matches!(
            storage.delete_memory(""),
            Err(CoreError::MemoryNotFound { .. })
        ));

        storage.clear_memories().unwrap();
        assert!(storage.list_memories().unwrap().is_empty());
    }

    #[test]
    fn memories_enforce_max_limit_only_on_insert() {
        let storage = Storage::open(":memory:").unwrap();
        for index in 0..MAX_MEMORIES {
            storage
                .upsert_memory(None, &format!("key_{index}"), &format!("value {index}"))
                .unwrap();
        }

        let err = storage
            .upsert_memory(None, "overflow", "one too many")
            .unwrap_err();
        assert!(matches!(err, CoreError::InvalidMemory { .. }));

        // Updating an existing memory still works at the cap.
        let existing = storage.list_memories().unwrap().into_iter().next().unwrap();
        let updated = storage
            .upsert_memory(Some(&existing.id), &existing.key, "updated at cap")
            .unwrap();
        assert_eq!(updated.id, existing.id);
        assert_eq!(updated.content, "updated at cap");

        // Deleting frees a slot for a new memory.
        storage.delete_memory(&existing.id).unwrap();
        let inserted = storage.upsert_memory(None, "overflow", "now fits").unwrap();
        assert_eq!(inserted.key, "overflow");
        assert_eq!(storage.list_memories().unwrap().len(), MAX_MEMORIES);
    }

    #[test]
    fn memories_reject_secrets_and_order_newest_first() {
        let storage = Storage::open(":memory:").unwrap();
        let err = storage
            .upsert_memory(None, "token", "sk-or-v1-secret")
            .unwrap_err();
        assert!(matches!(err, CoreError::InvalidMemory { .. }));
        let err = storage
            .upsert_memory(None, "token", "ya29.a0AfH6SMB")
            .unwrap_err();
        assert!(matches!(err, CoreError::InvalidMemory { .. }));
        assert!(storage.list_memories().unwrap().is_empty());

        let first = storage.upsert_memory(None, "a", "first").unwrap();
        std::thread::sleep(std::time::Duration::from_millis(2));
        let second = storage.upsert_memory(None, "b", "second").unwrap();
        let list = storage.list_memories().unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].id, second.id);
        assert_eq!(list[1].id, first.id);
    }
}
