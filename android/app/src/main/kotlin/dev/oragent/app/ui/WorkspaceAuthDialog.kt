package dev.oragent.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import uniffi.or_core.GoogleOAuthStatus

@Composable
fun WorkspaceAuthDialog(
    status: GoogleOAuthStatus?,
    isSigningIn: Boolean,
    strings: AppStrings,
    onSignInPkce: (clientId: String, clientSecret: String?) -> Unit,
    onSaveManualToken: (accessToken: String) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    var clientId by remember { mutableStateOf("") }
    var clientSecret by remember { mutableStateOf("") }
    var manualToken by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.workspaceDialogTitle) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (status?.isConnected == true) {
                        strings.workspaceStatusConnected
                    } else {
                        strings.workspaceStatusNotConnected
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (status?.isConnected == true) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                status?.clientIdPreview?.let { preview ->
                    Text(
                        text = "Client ID: $preview",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = strings.workspaceHintBody,
                    style = MaterialTheme.typography.bodySmall,
                )

                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    singleLine = true,
                    placeholder = { Text(strings.workspaceClientIdLabel) },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = clientSecret,
                    onValueChange = { clientSecret = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text(strings.workspaceClientSecretLabel) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        onSignInPkce(
                            clientId.trim(),
                            clientSecret.trim().ifEmpty { null },
                        )
                    },
                    enabled = !isSigningIn && (clientId.isNotBlank() || status?.hasClientConfig == true),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (isSigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(strings.workspaceSigningIn)
                    } else {
                        Text(strings.workspaceSignInBrowser)
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = strings.workspaceManualTokenLabel,
                    style = MaterialTheme.typography.labelMedium,
                )
                OutlinedTextField(
                    value = manualToken,
                    onValueChange = { manualToken = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("ya29....") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            onSaveManualToken(manualToken)
                            manualToken = ""
                        },
                        enabled = manualToken.isNotBlank(),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(strings.workspaceSaveManualToken)
                    }
                    if (status?.isConnected == true) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = strings.workspaceDisconnect,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.close)
            }
        },
    )
}
