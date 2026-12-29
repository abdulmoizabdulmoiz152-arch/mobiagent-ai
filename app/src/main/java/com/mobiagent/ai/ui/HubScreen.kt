package com.mobiagent.ai.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mobiagent.ai.memory.MemoryEntity

@Composable
fun HubScreen(viewModel: HomeViewModel, ui: AgentUiState) {
    var section by rememberSaveable { mutableIntStateOf(0) }
    val sections = listOf("Memory", "Projects", "Research", "Agents")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Workspace Hub", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sections.forEachIndexed { index, label ->
                FilterChip(selected = section == index, onClick = { section = index }, label = { Text(label) })
            }
        }
        when (section) {
            0 -> MemorySection(viewModel, ui)
            1 -> ProjectsSection(viewModel, ui)
            2 -> ResearchSection(viewModel, ui)
            else -> AgentsSection(viewModel, ui)
        }
    }
}

@Composable
private fun MemorySection(viewModel: HomeViewModel, ui: AgentUiState) {
    val memories by viewModel.memories.collectAsState()
    var search by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("fact") }
    var content by remember { mutableStateOf("") }
    var editingId by remember { mutableLongStateOf(-1L) }
    var editText by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(viewModel::exportMemoriesToUri)
    }
    Text(
        "Local-first encrypted memory. Rows are AES/GCM encrypted at rest with Android Keystore; " +
            "secrets/OTP/password-like text is rejected. Memory is injected into AI requests with provenance.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = search,
            onValueChange = { search = it; viewModel.refreshMemories(it) },
            label = { Text("Search memory") },
            singleLine = true,
            modifier = Modifier.weight(1f)
        )
        OutlinedButton(onClick = { exportLauncher.launch("mobiagent-memory.json") }, enabled = memories.isNotEmpty()) {
            Text("Export JSON")
        }
    }
    ui.memoryNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Add memory manually", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = category,
                    onValueChange = { category = it },
                    label = { Text("Category") },
                    singleLine = true,
                    modifier = Modifier.weight(0.4f)
                )
                OutlinedTextField(
                    value = content,
                    onValueChange = { content = it },
                    label = { Text("Fact / preference") },
                    modifier = Modifier.weight(0.6f)
                )
            }
            Button(
                onClick = {
                    viewModel.addMemory(category, content)
                    content = ""
                },
                enabled = content.isNotBlank()
            ) { Text("Save encrypted memory") }
        }
    }
    if (memories.isEmpty()) {
        Text("No saved memories match.", style = MaterialTheme.typography.bodySmall)
    }
    memories.forEach { memory ->
        MemoryCard(
            memory = memory,
            editing = editingId == memory.id,
            editText = editText,
            onEditTextChange = { editText = it },
            onStartEdit = { editingId = memory.id; editText = memory.content },
            onCancelEdit = { editingId = -1L },
            onSaveEdit = { viewModel.updateMemory(memory.id, editText); editingId = -1L },
            onPin = { viewModel.setMemoryPinned(memory, !memory.pinned) },
            onDelete = { viewModel.deleteMemory(memory.id) }
        )
    }
    Text(
        "Cloud sync: ${if (ui.cloudSyncOptIn) "requested but disabled (no approved backend configured)" else "off"}. " +
            "Local-only mode: ${if (ui.memoryLocalOnly) "on" else "off"}. High-sensitivity items are never cloud-eligible.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun MemoryCard(
    memory: MemoryEntity,
    editing: Boolean,
    editText: String,
    onEditTextChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSaveEdit: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "[${memory.category}] · sensitivity=${memory.sensitivity} · source=${memory.source} · confidence=${"%.2f".format(memory.confidence)}" +
                    if (memory.pinned) " · PINNED" else "",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (editing) {
                OutlinedTextField(value = editText, onValueChange = onEditTextChange, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onSaveEdit) { Text("Save") }
                    OutlinedButton(onClick = onCancelEdit) { Text("Cancel") }
                }
            } else {
                Text(memory.content, style = MaterialTheme.typography.bodyMedium)
                Row {
                    TextButton(onClick = onStartEdit) { Text("Edit") }
                    TextButton(onClick = onPin) { Text(if (memory.pinned) "Unpin" else "Pin") }
                    TextButton(onClick = onDelete) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun ProjectsSection(viewModel: HomeViewModel, ui: AgentUiState) {
    val files by viewModel.projectFiles.collectAsState()
    var path by remember { mutableStateOf("index.html") }
    var content by remember { mutableStateOf("") }
    var editingPath by remember { mutableStateOf<String?>(null) }
    var editContent by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(viewModel::startProjectExport)
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.importProject(it, overwriteExisting = false) }
    }
    Text(
        "Local project workspace with validated paths and SAF ZIP import/export. Import rejects path traversal, " +
            "oversized entries, binaries and duplicates, and never silently overwrites existing files.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { exportLauncher.launch("mobiagent-project.zip") }, enabled = files.isNotEmpty()) { Text("Export ZIP") }
        OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text("Import ZIP") }
    }
    ui.projectMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Create / replace project file", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Path (e.g., index.html, src/app.js)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("File content (UTF-8 text)") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
            Button(
                onClick = {
                    viewModel.createProjectFile(path, content)
                    content = ""
                },
                enabled = path.isNotBlank() && content.isNotEmpty()
            ) { Text("Save file") }
        }
    }
    if (files.isEmpty()) {
        Text("Workspace is empty.", style = MaterialTheme.typography.bodySmall)
    }
    files.forEach { file ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(file.path, style = MaterialTheme.typography.titleSmall)
                Text("${file.content.length} chars", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (editingPath == file.path) {
                    OutlinedTextField(value = editContent, onValueChange = { editContent = it }, modifier = Modifier.fillMaxWidth(), minLines = 2)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            viewModel.createProjectFile(file.path, editContent)
                            editingPath = null
                        }) { Text("Save") }
                        OutlinedButton(onClick = { editingPath = null }) { Text("Cancel") }
                    }
                } else {
                    Row {
                        TextButton(onClick = { editingPath = file.path; editContent = file.content }) { Text("Edit") }
                        TextButton(onClick = { viewModel.deleteProjectFile(file.path) }) { Text("Delete") }
                    }
                }
            }
        }
    }
    if (ui.projectImportNeedsOverwrite) {
        AlertDialog(
            onDismissRequest = viewModel::cancelProjectImportOverwrite,
            title = { Text("Overwrite existing project files?") },
            text = { Text(ui.projectMessage ?: "Some imported files already exist. Confirm to overwrite only those paths.") },
            confirmButton = { TextButton(onClick = viewModel::confirmProjectImportOverwrite) { Text("Confirm overwrite") } },
            dismissButton = { TextButton(onClick = viewModel::cancelProjectImportOverwrite) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ResearchSection(viewModel: HomeViewModel, ui: AgentUiState) {
    val history by viewModel.researchHistory.collectAsState()
    var query by remember { mutableStateOf("") }
    Text(
        "In-chat web research via DuckDuckGo lite. Summaries are extractive from retrieved snippets only; " +
            "failures never invent sources. Results are stored locally as research history.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Research query") }, singleLine = true, modifier = Modifier.weight(1f))
        Button(onClick = { viewModel.runResearch(query) }, enabled = query.isNotBlank() && !ui.researchBusy) {
            Text(if (ui.researchBusy) "Searching…" else "Search")
        }
    }
    ui.researchSummary?.let { summary ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Summary & citations", style = MaterialTheme.typography.titleSmall)
                Text(summary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text("Recent research history (${history.size})", style = MaterialTheme.typography.titleSmall)
    if (history.isEmpty()) {
        Text("No research saved yet.", style = MaterialTheme.typography.bodySmall)
    }
    history.take(20).forEach { item ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, style = MaterialTheme.typography.bodyMedium)
                Text(item.url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                if (item.snippet.isNotBlank()) Text(item.snippet.take(240), style = MaterialTheme.typography.bodySmall)
                Text("Query: ${item.query} · source: ${item.source}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun AgentsSection(viewModel: HomeViewModel, ui: AgentUiState) {
    var goal by remember { mutableStateOf("") }
    Text(
        "Multi-agent workflow: Project Manager plan → dependency-ordered specialist tasks → retries/fallback → Reviewer. " +
            "Sensitive memory, screen frames and credentials are never shared between agents. Conflicts are surfaced, not auto-merged.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    OutlinedTextField(value = goal, onValueChange = { goal = it }, label = { Text("Goal for specialist agents") }, modifier = Modifier.fillMaxWidth(), minLines = 2)
    Button(onClick = { viewModel.runOrchestrator(goal) }, enabled = goal.isNotBlank() && !ui.orchestratorRunning) {
        Text(if (ui.orchestratorRunning) "Running workflow…" else "Run multi-agent workflow")
    }
    if (!ui.hasApiKey) {
        Text("A Gemini API key is required; none is configured.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    ui.orchestratorReport?.let { report ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Orchestration report", style = MaterialTheme.typography.titleSmall)
                Text(report, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
