package fileorganizer.app.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import fileorganizer.app.R
import fileorganizer.app.utils.AdHelper

@Composable
private fun ResultConfirmation(state: OperationResultState, result: OperationResult) {
    val context = LocalContext.current
    TextButton(onClick = {
        if (state.confirm(result)) AdHelper.showAfterSuccess(context)
    }) {
        Text(stringResource(R.string.action_ok))
    }
}

@Composable
internal fun OperationResultDialog(state: OperationResultState) {
    val current by state.outcome.collectAsState()
    val result = current?.takeUnless { it.acknowledged } ?: return
    AlertDialog(
        onDismissRequest = { state.dismiss(result) },
        text = { Text(result.message, style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { ResultConfirmation(state, result) }
    )
}

@Composable
internal fun OperationResultMessage(state: OperationResultState) {
    val current by state.outcome.collectAsState()
    val result = current?.takeUnless { it.acknowledged } ?: return
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = result.message,
            modifier = Modifier.weight(1f),
            color = if (result.succeeded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        if (result.succeeded) ResultConfirmation(state, result)
    }
}
