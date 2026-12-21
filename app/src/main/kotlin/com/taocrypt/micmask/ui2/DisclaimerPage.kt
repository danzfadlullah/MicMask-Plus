package com.taocrypt.micmask.ui2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** About → Disclaimer: copyright ownership, model/material rights, user code of conduct, privacy and liability limits. */
@Composable
fun DisclaimerPage() {
    val sections = listOf(
        tr("About this software") to tr("MicMask is a free, open-source Android voice changer released under GPL-3.0 with public source code. It is provided \"as is\" without warranty of any kind, express or implied. You use it at your own risk."),
        tr("Copyright") to tr("The code is copyright of the MicMask contributors; parts are adapted from atri-vc and mobile-rvc (both MIT). Third-party components belong to their respective authors; see the project's NOTICE file for licenses. The MicMask name and icon identify this project only; forks must use a different name and icon."),
        tr("Voice models & assets") to tr("The app ships with no voice models. Model repositories and sound packs are community-maintained; all rights to models, voices and assets belong to their owners, and the author neither reviews nor guarantees their origin or licensing. Make sure you have the right to use anything before downloading, importing or using it. Rights holders can file a takedown request in the repository and it will be handled promptly after verification."),
        tr("User guidelines") to tr("Do not use this app to impersonate others, defraud, harass, defame, or spread illegal or harmful content. Do not imitate or use the voice of a real person (including public figures) for public or commercial use without their consent. Follow platform rules and local laws in games, streams and calls. When publishing synthesized voice content, clearly label it as synthetic as required by law."),
        tr("Privacy") to tr("Voice changing, recording and model inference all run on your device; recordings and models are never uploaded. The network is used to check for updates, download models and assets, read the sponsor list, and fetch announcements and recommendations. After you accept the notice, basic stats are reported: app launches, views and clicks of announcements and recommendations, plus app version, system language and a random install ID. Optional anonymous analytics is checked by default in the consent dialog; when on, it also reports device model, OS version, feature-usage events and crash info (no recordings or personal info). You can turn it off any time in About → Other. Logs stay on your device; only when you export and share them yourself, or submit via \"Feedback\", are the text you entered and the logs and screenshots you chose uploaded."),
        tr("Limitation of liability") to tr("The author and contributors are not liable for any direct or indirect loss arising from the use of, or inability to use, this software, nor for any consequences of a user's violation of laws or these guidelines; the user bears full responsibility."),
        tr("Consent & updates") to tr("By continuing to use this software, you confirm you have read and agree to the above. This statement may change with updates; the latest version applies."),
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        sections.forEach { (t, b) ->
            SmallTitle(t)
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(b, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.padding(16.dp))
            }
        }
        Text(tr("This statement is not legal advice."), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
    }
}
