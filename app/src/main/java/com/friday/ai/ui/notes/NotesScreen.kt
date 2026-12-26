package com.friday.ai.ui.notes

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.friday.ai.core.SpokenWhen
import com.friday.ai.data.local.entity.NoteEntity
import com.friday.ai.ui.theme.ArcCyan
import com.friday.ai.ui.theme.HudBackground
import com.friday.ai.ui.theme.HudNote
import com.friday.ai.ui.theme.HudPanel
import com.friday.ai.ui.theme.HudStatus
import com.friday.ai.ui.theme.HudTopBar
import com.friday.ai.ui.theme.OnBackground
import com.friday.ai.ui.theme.hudFieldColors
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.koin.androidx.compose.koinViewModel

/** Everything the owner asked to write down, newest first. */
@Composable
fun NotesScreen(onNavigateBack: () -> Unit, viewModel: NotesViewModel = koinViewModel()) {
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val context = LocalContext.current
    NotesLayout(notes, query, viewModel::search, onNavigateBack, onShare = { share(context, it) }, viewModel::delete)
}

/** Without the view model, so it can be drawn on its own. */
@Composable
internal fun NotesLayout(
    notes: List<NoteEntity>?,
    query: String,
    onSearch: (String) -> Unit,
    onNavigateBack: () -> Unit,
    onShare: (NoteEntity) -> Unit,
    onDelete: (NoteEntity) -> Unit
) {
    var deleting by remember { mutableStateOf<NoteEntity?>(null) }
    HudBackground {
        Column(Modifier.fillMaxSize()) {
            HudTopBar(
                title = "ЗАМЕТКИ",
                status = HudStatus(if (notes == null) "Загрузка" else "Записей: ${notes.size}"),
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
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = onSearch,
                        label = { Text("Поиск") },
                        singleLine = true,
                        colors = hudFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (notes != null && notes.isEmpty()) {
                    item {
                        HudNote(
                            if (query.isBlank()) "Пока пусто. Скажите: «Пятница, запиши: …»." else "Ничего не нашлось."
                        )
                    }
                }
                items(notes.orEmpty(), key = { it.id }) { note ->
                    NotePanel(note, onShare = { onShare(note) }, onDelete = { deleting = note })
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }
    }
    deleting?.let { note ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Удалить заметку?") },
            text = { Text("«${note.text}» — вернуть её будет нельзя.") },
            confirmButton = { TextButton(onClick = { onDelete(note); deleting = null }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Отмена") } }
        )
    }
}

@Composable
private fun NotePanel(note: NoteEntity, onShare: () -> Unit, onDelete: () -> Unit) {
    val written = LocalDateTime.ofInstant(Instant.ofEpochMilli(note.createdAt), ZoneId.systemDefault())
    HudPanel(SpokenWhen.stamp(written, LocalDateTime.now())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                note.text, style = MaterialTheme.typography.bodyLarge, color = OnBackground,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = "Поделиться", tint = ArcCyan)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "Удалить", tint = ArcCyan)
            }
        }
    }
}

private fun share(context: Context, note: NoteEntity) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, note.text)
    context.startActivity(Intent.createChooser(send, "Заметка").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
