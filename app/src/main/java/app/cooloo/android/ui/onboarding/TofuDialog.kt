package app.cooloo.android.ui.onboarding

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
fun TofuConfirmDialog(
    host: String,
    port: Int,
    fingerprint: String,
    onTrust: () -> Unit,
    onReject: () -> Unit
) {
    val formatted = fingerprint.chunked(8).joinToString(" ")
    AlertDialog(
        onDismissRequest = onReject,
        title = { Text("首次连接服务器核验 (TOFU)") },
        text = {
            Column {
                Text(
                    "正在连接 $host:$port，请在确认服务端公钥指纹无误后再继续握手（未确认前不会发送本机身份）。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    formatted,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        confirmButton = {
            Button(onClick = onTrust) {
                Text("信任并连接")
            }
        },
        dismissButton = {
            TextButton(onClick = onReject) {
                Text("中止")
            }
        }
    )
}

@Composable
fun TofuMismatchDialog(
    endpoint: String,
    expectedFingerprint: String,
    actualFingerprint: String,
    onResetAndReconnect: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                "警告：服务器指纹已变更",
                color = MaterialTheme.colorScheme.error
            )
        },
        text = {
            Column {
                Text(
                    "$endpoint 的 Noise 公钥指纹与本地记录不匹配，已阻断连接以防中间人攻击。",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                Text("已固定指纹：", style = MaterialTheme.typography.labelSmall)
                Text(
                    expectedFingerprint.chunked(16).joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(Modifier.height(8.dp))
                Text("当前收到指纹：", style = MaterialTheme.typography.labelSmall)
                Text(
                    actualFingerprint.chunked(16).joinToString("\n"),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        confirmButton = {
            OutlinedButton(
                onClick = onResetAndReconnect,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error
                )
            ) {
                Text("解除旧指纹并重连")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("保持阻断")
            }
        }
    )
}
