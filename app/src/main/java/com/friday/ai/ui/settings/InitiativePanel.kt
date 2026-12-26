package com.friday.ai.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.ai.core.proactive.ProactivePolicy
import com.friday.ai.core.proactive.SuggestionKind
import com.friday.ai.ui.theme.HudNote
import com.friday.ai.ui.theme.HudPanel
import com.friday.ai.ui.theme.HudSwitchRow
import org.koin.androidx.compose.koinViewModel

@Composable
fun InitiativePanel(viewModel: InitiativeViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    HudPanel("Инициатива") {
        HudNote(
            "Пятница сама напоминает о важном: вслух — в наушниках, машине или при включённом экране; ночью, в " +
                "«Не беспокоить» и на звонке — только уведомлением. Не больше ${ProactivePolicy.PER_DAY} раз в день. " +
                "«Не напоминай об этом» выключает такие напоминания."
        )
        HudSwitchRow(
            title = "Говорить первой", subtitle = "Выключено — Пятница только отвечает",
            checked = state.enabled, onChange = viewModel::enable
        )
        SuggestionKind.entries.forEach { kind ->
            HudSwitchRow(
                title = kind.title, subtitle = kind.about, checked = kind !in state.off,
                enabled = state.enabled, onChange = { viewModel.allow(kind, it) }
            )
        }
    }
}
