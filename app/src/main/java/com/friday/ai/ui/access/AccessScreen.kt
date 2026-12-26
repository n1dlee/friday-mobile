package com.friday.ai.ui.access

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.ai.core.capabilities.AccessPlan
import com.friday.ai.ui.diagnostics.basicPermissions
import com.friday.ai.ui.diagnostics.rememberFixer
import com.friday.ai.ui.theme.ArcAmber
import com.friday.ai.ui.theme.ArcCyan
import com.friday.ai.ui.theme.HudBackground
import com.friday.ai.ui.theme.HudButton
import com.friday.ai.ui.theme.HudNote
import com.friday.ai.ui.theme.HudOutlinedButton
import com.friday.ai.ui.theme.HudPanel
import com.friday.ai.ui.theme.HudReadout
import com.friday.ai.ui.theme.HudStatus
import com.friday.ai.ui.theme.HudTopBar
import com.friday.ai.ui.theme.OnBackground
import org.koin.androidx.compose.koinViewModel

/** Every permission Friday needs, given once: one button that always does the next thing left. */
@Composable
fun AccessScreen(onNavigateBack: () -> Unit, viewModel: AccessViewModel = koinViewModel()) {
    val steps by viewModel.steps.collectAsStateWithLifecycle()
    // Back from a system screen, what was allowed there is already ticked.
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val fixer = rememberFixer(onOpenSettings = onNavigateBack, onChanged = viewModel::refresh)
    val basics = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refresh()
    }
    AccessLayout(steps, onNavigateBack) { step ->
        step.fix?.let(fixer) ?: basics.launch(basicPermissions)
    }
}

/** Without the view model, so it can be drawn on its own. */
@Composable
internal fun AccessLayout(
    steps: List<AccessPlan.Step>?,
    onNavigateBack: () -> Unit,
    onAllow: (AccessPlan.Step) -> Unit
) {
    val all = steps.orEmpty()
    val next = AccessPlan.next(all)
    HudBackground {
        Column(Modifier.fillMaxSize()) {
            HudTopBar(
                title = "ДОСТУПЫ",
                status = HudStatus(if (steps == null) "Проверяю" else "Готово ${all.count { it.done }} из ${all.size}"),
                navigation = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад", tint = OnBackground)
                    }
                }
            )
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item { Spacer(Modifier.height(4.dp)) }
                item {
                    HudNote(
                        "Android просит разрешить каждую возможность один раз. Пройдите список сейчас — " +
                            "и Пятница больше не будет спрашивать. Любой пункт можно пропустить."
                    )
                }
                item {
                    HudButton(
                        onClick = { next?.let(onAllow) ?: onNavigateBack() },
                        enabled = steps != null,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(next?.let { "Дальше: ${it.title}" } ?: "Всё готово") }
                }
                itemsIndexed(all, key = { _, step -> step.id }) { i, step ->
                    HudPanel(step.title, index = i + 1) {
                        HudReadout(
                            "Статус", if (step.done) "ЕСТЬ" else "НЕТ",
                            valueColor = if (step.done) ArcCyan else ArcAmber
                        )
                        HudNote(step.why)
                        if (!step.done) {
                            HudOutlinedButton(onClick = { onAllow(step) }, modifier = Modifier.fillMaxWidth()) {
                                Text("Разрешить")
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
}
