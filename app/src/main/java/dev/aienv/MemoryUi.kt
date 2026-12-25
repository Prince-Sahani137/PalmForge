package dev.aienv

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryDialog(
    title: String, initialText: String, initialCategory: String, initialPinned: Boolean,
    showScope: Boolean, initialGlobal: Boolean, confirm: String,
    onDismiss: () -> Unit, onSave: (String, String, Boolean, Boolean) -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    var category by remember { mutableStateOf(initialCategory) }
    var pinned by remember { mutableStateOf(initialPinned) }
    var global by remember { mutableStateOf(initialGlobal) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Note") }, minLines = 2)
                Text("Category", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MEMORY_CATEGORIES.forEach { c -> FilterChip(category == c, { category = c }, label = { Text(categoryTitle(c)) }) }
                }
                if (showScope) {
                    Text("Applies to", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(global, { global = true }, label = { Text("Every project") })
                        FilterChip(!global, { global = false }, label = { Text("This project only") })
                    }
                }
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(pinned, { pinned = it })
                    Text("Always include in prompts (pinned)", fontSize = 13.sp)
                }
            }
        },
        confirmButton = { Button({ onDismiss(); onSave(text.trim(), category, pinned, global) }, enabled = text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ColumnScope.MemoryScreen(vm: ChatModel) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    var query by remember { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    var onlyProject by rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Fact?>(null) }
    val project = vm.currentProject
    // System folder picker for the optional Obsidian export.
    val pickVault = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            vm.exportMemoriesTo(uri.toString())
        }
    }
    val shown = filterMemories(vm.memoryAll, query, if (onlyProject && project != null) project.id else null, category)

    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        Text("Persistent memory", style = MaterialTheme.typography.titleLarge)
        Text("Notes are kept on this phone and retrieved into new chats: user profile and preferences are always included, project notes and facts only when their words match your message. Pinned notes are always included.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), placeholder = { Text("Search memories") }, singleLine = true)
            Button({ adding = true }) { Text("Add") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Pill("All types", selected = category.isEmpty()) { category = "" }
            MEMORY_CATEGORIES.forEach { c -> Pill(categoryTitle(c), selected = category == c) { category = c } }
            if (project != null) Pill("Only ${project.name}", selected = onlyProject) { onlyProject = !onlyProject }
        }
        if (vm.memoryAll.isNotEmpty() && (shown.isEmpty() && (query.isNotBlank() || category.isNotEmpty() || onlyProject))) {
            Text("No notes match these filters.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (vm.memoryAll.isEmpty()) {
            Text("Nothing saved yet. Add a note here, or use /remember in chat, e.g. \"/remember pref: reply in short bullet points\".",
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        shown.forEach { f ->
            Panel {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(categoryTitle(f.category).uppercase(), color = colors.primary, style = MaterialTheme.typography.labelSmall)
                    Spacer(Modifier.width(8.dp))
                    Text(if (f.project.isEmpty()) "everywhere" else "project", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                    if (f.pinned) { Spacer(Modifier.width(8.dp)); Text("PINNED", color = colors.primary, style = MaterialTheme.typography.labelSmall) }
                }
                Text(f.text, style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ editing = f }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Edit") }
                    TextButton({ vm.toggleMemoryPinned(f) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text(if (f.pinned) "Unpin" else "Pin") }
                    TextButton({ vm.deleteMemory(f.id) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Delete") }
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        Text("Obsidian (optional)", style = MaterialTheme.typography.titleMedium)
        Text("Export all memories as one Markdown note into an Obsidian vault folder you choose. It is a one-way export; notes are not read back from the vault.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedButton({ pickVault.launch(null) }, enabled = vm.memoryAll.isNotEmpty()) { Text("Export to Obsidian folder") }
    }
    if (adding) MemoryDialog(
        "New memory", "", MEMORY_FACT, false, showScope = true, initialGlobal = project == null, confirm = "Save",
        onDismiss = { adding = false },
    ) { text, cat, pinned, global ->
        vm.addMemory(text, cat, if (global) "" else project?.id.orEmpty(), pinned)
    }
    editing?.let { f ->
        MemoryDialog(
            "Edit memory", f.text, f.category, f.pinned, showScope = false, initialGlobal = f.project.isEmpty(), confirm = "Save",
            onDismiss = { editing = null },
        ) { text, cat, pinned, _ -> vm.updateMemory(f.id, text, cat, pinned, f.project) }
    }
}
