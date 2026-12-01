package app.veil.ui.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.veil.ui.ChatViewModel
import app.veil.ui.widget.ScreenTopBar

@Composable
fun VerifyContactScreen(contactId: String, viewModel: ChatViewModel) {
    val contact = viewModel.contact(contactId)
    val safetyNumber = remember(contactId) { viewModel.safetyNumber(contactId) }
    Column(Modifier.fillMaxSize()) {
        ScreenTopBar("Verify contact", onBack = viewModel::goBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(contact?.displayName ?: "Unknown contact", fontWeight = FontWeight.SemiBold)
            Text("Compare these 60 digits using a second channel: a call, in person, or another trusted messenger.")
            Text(
                safetyNumber.chunked(5).joinToString(" "),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                "If any digit differs, do not verify. Remove the contact and exchange a new invite.",
                color = MaterialTheme.colorScheme.error
            )
            Button(onClick = { viewModel.verifyContact(contactId) }) { Text("The digits match") }
        }
    }
}
