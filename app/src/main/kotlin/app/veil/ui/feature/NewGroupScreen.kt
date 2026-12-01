package app.veil.ui.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar

@Composable
fun NewGroupScreen(viewModel: ChatViewModel) {
    var name by remember { mutableStateOf("") }
    val selected = remember { mutableStateOf(setOf<String>()) }
    val contacts by viewModel.contacts.collectAsStateWithLifecycle()
    val verified = contacts.filter { it.verified }
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("New private group", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedTextField(value = name, onValueChange = { name = it.take(64) }, label = { Text("Group name") }, singleLine = true)
            Text("Select up to seven verified contacts. All members must be online during setup.")
            verified.forEach { contact ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = contact.userId in selected.value,
                        onCheckedChange = { checked ->
                            selected.value = if (checked) selected.value + contact.userId else selected.value - contact.userId
                        }
                    )
                    Text(contact.displayName)
                }
            }
            if (verified.isEmpty()) Text("Verify at least one contact first.", color = MaterialTheme.colorScheme.error)
            Button(
                onClick = { viewModel.createGroup(name, selected.value.toList()) },
                enabled = name.isNotBlank() && selected.value.isNotEmpty()
            ) { Text("Create group") }
        }
    }
}
