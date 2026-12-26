package com.friday.ai.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.ai.service.local.LocalModelStore.State
import com.friday.ai.ui.theme.ArcCyan
import com.friday.ai.ui.theme.HudButton
import com.friday.ai.ui.theme.HudNote
import com.friday.ai.ui.theme.HudOutlinedButton
import com.friday.ai.ui.theme.HudPanel
import com.friday.ai.ui.theme.HudReadout
import com.friday.ai.ui.theme.OnBackground
import org.koin.androidx.compose.koinViewModel

@Composable
fun LocalModelPanel(viewModel: LocalModelViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    HudPanel("Офлайн-ИИ · Gemma") {
        HudNote(
            "Без интернета, или когда у Groq закончился минутный лимит, Пятница думает на самом телефоне. " +
                "Отвечает проще и медленнее, в интернет не заглядывает. Модель — 2,5 ГБ, скачивается один раз по Wi-Fi."
        )
        HudReadout(
            "Модель",
            when (val s = state) {
                State.Absent -> "НЕ СКАЧАНА"
                is State.Downloading -> "ЗАГРУЗКА ${s.percent} %"
                State.Checking -> "ПРОВЕРЯЮ ФАЙЛ"
                State.Ready -> "ГОТОВА"
                is State.Failed -> "ОШИБКА"
            },
            valueColor = if (state == State.Ready) ArcCyan else OnBackground
        )
        (state as? State.Failed)?.let { HudNote(it.reason) }
        when {
            !viewModel.enoughMemory && state != State.Ready ->
                HudNote("На этом телефоне мало памяти: нужно от 8 ГБ. Команды без интернета работают и так.")
            state is State.Absent || state is State.Failed ->
                HudButton(onClick = viewModel::download, modifier = Modifier.fillMaxWidth()) { Text("Скачать") }
            else -> HudOutlinedButton(onClick = viewModel::remove, modifier = Modifier.fillMaxWidth()) {
                Text(if (state == State.Ready) "Удалить, освободить 2,5 ГБ" else "Отменить")
            }
        }
    }
}
