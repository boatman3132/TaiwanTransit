package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.provider.metro.TRTCClient
import com.louishsueh.taiwantransit.provider.metro.TRTCCredentials
import com.louishsueh.taiwantransit.provider.metro.TRTCCredentialsStore
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormLabel
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PlainTextField
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.footer
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.paragraphRowPadding
import com.louishsueh.taiwantransit.ui.components.rememberScope
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** 設定 › 臺北捷運金鑰：填自己的北捷 API 帳密，連線測試通過才儲存 */
@Composable
fun TRTCSettingsView() = NavigationPage("臺北捷運金鑰") { insets ->
    val settings = app.settings
    val uri = LocalUriHandler.current
    val focus = LocalFocusManager.current
    val scope = rememberScope()
    val saved = remember { TRTCCredentialsStore.saved() }
    var username by remember { mutableStateOf(saved?.username ?: "") }
    var password by remember { mutableStateOf(saved?.password ?: "") }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }

    suspend fun saveAndVerify() {
        val credentials = TRTCCredentials(username, password)
        isVerifying = true
        try {
            TRTCClient.shared.verify(credentials)
            TRTCCredentialsStore.save(credentials)
            settings.reloadTRTCStatus()
            status = "連線成功！已啟用臺北捷運的進站倒數、列車位置與車廂擁擠度。"
            statusIsError = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            status = "連線失敗：${e.userMessage}"
            statusIsError = true
        } finally {
            isVerifying = false
        }
    }

    Form(insets) {
        FormSection(isFirst = true) {
            row(padding = paragraphRowPadding) {
                Text(
                    "臺北捷運公司核發的 API 帳號與密碼，用來顯示列車到站倒數、列車位置與車廂擁擠度。需要向臺北捷運公司申請；沒有的話，進站資訊改用 TDX。帳密存在這支手機裡，只會送到臺北捷運的伺服器。",
                    color = secondaryText, style = TextStyles.footnote.paragraph,
                )
            }
            row(onClick = { uri.openUri(TRTCClient.registerURL) }) {
                FormLabel("使用規範與申請方式", "arrow.up.right.square")
            }
        }

        val options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
        FormSection("API 帳號密碼") {
            row { PlainTextField(username, { username = it }, "帳號", Modifier.weight(1f).testTag("trtc.username"), keyboardOptions = options) }
            row {
                PlainTextField(
                    password, { password = it }, "密碼", Modifier.weight(1f).testTag("trtc.password"),
                    keyboardOptions = options, visualTransformation = PasswordVisualTransformation(),
                )
            }
        }

        val canSave = username.isNotBlank() && password.isNotBlank() && !isVerifying
        FormSection(
            footerContent = status?.let { { Text(it, color = if (statusIsError) etaRed else theme.accent, style = TextStyles.footnote.footer) } },
        ) {
            row(onClick = if (canSave) ({
                focus.clearFocus()
                scope.launch { saveAndVerify() }
            }) else null) {
                Text("儲存並測試連線", Modifier.testTag("trtc.verify"), color = if (canSave) theme.accent else colors.tertiaryLabel)
                if (isVerifying) {
                    Spacer(Modifier.weight(1f))
                    Spinner()
                }
            }
            if (settings.trtcSource == TRTCCredentialsStore.Source.user) row(onClick = {
                TRTCCredentialsStore.save(null)
                username = ""
                password = ""
                settings.reloadTRTCStatus()
                status = "已清除。"
                statusIsError = false
            }) { Text("清除帳密", color = colors.red) }
        }
    }
}
