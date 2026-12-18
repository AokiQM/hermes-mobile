package com.m57.hermescontrol.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.m57.hermescontrol.util.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 把动态英文文案异步翻成中文（带缓存）；已是中文或翻译失败时返回原文。 */
@Composable
internal fun rememberUiTranslation(text: String): String {
    val context = LocalContext.current
    var result by remember(text) { mutableStateOf(text) }
    LaunchedEffect(text) {
        result =
            if (Translator.needsTranslation(text)) {
                withContext(Dispatchers.IO) { Translator.translate(context, text) }
            } else {
                text
            }
    }
    return result
}
