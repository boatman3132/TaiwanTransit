package com.louishsueh.taiwantransit.feature.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.louishsueh.taiwantransit.core.app
import com.louishsueh.taiwantransit.net.userMessage
import com.louishsueh.taiwantransit.persistence.TDXCredentials
import com.louishsueh.taiwantransit.persistence.TDXCredentialsStore
import com.louishsueh.taiwantransit.provider.tdx.TDXCity
import com.louishsueh.taiwantransit.provider.tdx.TDXClient
import com.louishsueh.taiwantransit.provider.tdx.TDXRouteIndex
import com.louishsueh.taiwantransit.ui.colors
import com.louishsueh.taiwantransit.ui.components.Form
import com.louishsueh.taiwantransit.ui.components.FormLabel
import com.louishsueh.taiwantransit.ui.components.FormSection
import com.louishsueh.taiwantransit.ui.components.LabeledContent
import com.louishsueh.taiwantransit.ui.components.NavigationPage
import com.louishsueh.taiwantransit.ui.components.PageTask
import com.louishsueh.taiwantransit.ui.components.PlainTextField
import com.louishsueh.taiwantransit.ui.components.Spinner
import com.louishsueh.taiwantransit.ui.components.Symbol
import com.louishsueh.taiwantransit.ui.components.Text
import com.louishsueh.taiwantransit.ui.components.TextStyles
import com.louishsueh.taiwantransit.ui.components.footer
import com.louishsueh.taiwantransit.ui.components.labelSeparatorStart
import com.louishsueh.taiwantransit.ui.components.paragraph
import com.louishsueh.taiwantransit.ui.components.paragraphRowPadding
import com.louishsueh.taiwantransit.ui.components.rememberScope
import com.louishsueh.taiwantransit.ui.etaRed
import com.louishsueh.taiwantransit.ui.secondaryText
import com.louishsueh.taiwantransit.ui.theme
import com.louishsueh.taiwantransit.util.Fmt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun TDXSettingsView() = NavigationPage("TDX 金鑰") { insets ->
    val settings = app.settings
    val uri = LocalUriHandler.current
    val focus = LocalFocusManager.current
    val scope = rememberScope()
    val saved = remember { TDXCredentialsStore.load() }
    var clientID by remember { mutableStateOf(saved?.clientID ?: "") }
    var clientSecret by remember { mutableStateOf(saved?.clientSecret ?: "") }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }

    suspend fun saveAndVerify() {
        val credentials = TDXCredentials(clientID.trim(), clientSecret.trim())
        isVerifying = true
        try {
            TDXClient.shared.verify(credentials)
            TDXCredentialsStore.save(credentials)
            settings.reloadTDXStatus()
            status = "連線成功！已啟用 TDX 全台資料。"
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
                    "TDX（交通部運輸資料流通服務）提供全台公車、臺鐵、高鐵、捷運與公共自行車的即時資料。免費註冊會員後，在「會員中心 › 資料服務 › API 金鑰」可取得 Client ID 與 Client Secret。",
                    color = secondaryText, style = TextStyles.footnote.paragraph,
                )
            }
            row(onClick = { uri.openUri(TDXClient.registerURL) }) {
                FormLabel("前往 TDX 註冊（免費）", "arrow.up.right.square")
            }
        }

        val options = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
        FormSection("API 金鑰") {
            row { PlainTextField(clientID, { clientID = it }, "Client ID", Modifier.weight(1f).testTag("tdx.clientID"), keyboardOptions = options) }
            row {
                PlainTextField(
                    clientSecret, { clientSecret = it }, "Client Secret", Modifier.weight(1f).testTag("tdx.clientSecret"),
                    keyboardOptions = options, visualTransformation = PasswordVisualTransformation(),
                )
            }
        }

        val canSave = clientID.isNotBlank() && clientSecret.isNotBlank() && !isVerifying
        FormSection(
            footerContent = status?.let { { Text(it, color = if (statusIsError) etaRed else theme.accent, style = TextStyles.footnote.footer) } },
        ) {
            row(onClick = if (canSave) ({
                focus.clearFocus()
                scope.launch { saveAndVerify() }
            }) else null) {
                Text("儲存並測試連線", color = if (canSave) theme.accent else colors.tertiaryLabel)
                if (isVerifying) {
                    Spacer(Modifier.weight(1f))
                    Spinner()
                }
            }
            if (settings.tdxConfigured) row(onClick = {
                TDXCredentialsStore.save(null)
                clientID = ""
                clientSecret = ""
                settings.reloadTDXStatus()
                status = "已清除，改用免金鑰資料。"
                statusIsError = false
            }) { Text("清除金鑰", color = colors.red) }
        }
    }
}

@Composable
fun TDXCitiesView() = NavigationPage("公車查詢縣市") { insets ->
    val settings = app.settings
    val scope = rememberScope()
    val indexStatus = remember { mutableStateMapOf<TDXCity, TDXRouteIndex.Status>() }
    var isRefreshingIndex by remember { mutableStateOf(false) }
    var indexError by remember { mutableStateOf<String?>(null) }

    suspend fun loadIndexStatus() {
        for (s in TDXRouteIndex.shared.statuses()) indexStatus[s.city] = s
    }

    suspend fun refreshIndex() {
        isRefreshingIndex = true
        indexError = null
        try {
            for (city in settings.tdxCities) {
                try {
                    TDXRouteIndex.shared.refresh(city)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    indexError = "${city.zhName}：${e.userMessage}"
                }
                loadIndexStatus()
            }
        } finally {
            isRefreshingIndex = false
        }
    }

    /** 至少保留一個縣市 */
    fun toggle(city: TDXCity) {
        if (city !in settings.tdxCities) settings.tdxCities += city
        else if (settings.tdxCities.size > 1) settings.tdxCities -= city
    }

    PageTask { loadIndexStatus() }
    Form(insets) {
        FormSection(isFirst = true, footer = "搜尋公車路線時會在勾選縣市的路線中搜尋。附近站牌與收藏不受影響。") {
            for (city in TDXCity.entries) row(onClick = { toggle(city) }) {
                Text(city.zhName, Modifier.weight(1f))
                if (city in settings.tdxCities) Symbol("checkmark", 17, weight = FontWeight.Medium, tint = theme.accent, description = "已勾選")
            }
        }
        FormSection(
            "本機路線資料",
            footer = "每個縣市的路線清單只向 TDX 下載一次並存在手機裡（每 7 天自動更新），之後搜尋路線不再呼叫 TDX，不會用到流量額度。",
        ) {
            for (city in TDXCity.entries.filter { it in settings.tdxCities }) row {
                LabeledContent(city.zhName, indexStatus[city]?.let { "${Fmt.number(it.routeCount)} 條・${Fmt.monthDayTime(it.fetchedAt)}" } ?: "搜尋時下載")
            }
            row(onClick = if (isRefreshingIndex) null else ({ scope.launch { refreshIndex() } }), separatorStart = labelSeparatorStart) {
                val color = if (isRefreshingIndex) colors.tertiaryLabel else theme.accent
                FormLabel("重新下載路線資料", "arrow.clockwise", color)
                if (isRefreshingIndex) {
                    Spacer(Modifier.weight(1f))
                    Spinner()
                }
            }
            indexError?.let { row(padding = paragraphRowPadding) { Text(it, color = etaRed, style = TextStyles.footnote.paragraph) } }
        }
    }
}
