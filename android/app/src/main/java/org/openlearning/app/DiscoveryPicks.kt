package org.openlearning.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

data class DiscoveryInterest(val id: String, val label: String)
data class ArticlePick(
    val id: String,
    val title: String,
    val url: String,
    val publisher: String,
    val publishedAt: String?,
    val matchedInterests: List<String>,
)
data class DiscoveryPicks(val interests: List<DiscoveryInterest>, val items: List<ArticlePick>)

@Composable
internal fun DiscoveryRecommendations(config: Connection, model: LearningViewModel) {
    val preferences = LocalContext.current.getSharedPreferences("discovery_interests", 0)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = config.scope
    var selected by remember(scope) {
        mutableStateOf(preferences.getStringSet(scope, emptySet()).orEmpty().toSet())
    }
    var response by remember(scope) { mutableStateOf<DiscoveryPicks?>(null) }
    var failed by remember(scope) { mutableStateOf(false) }
    var refreshing by remember(scope) { mutableStateOf(true) }
    var refresh by remember(scope) { mutableIntStateOf(0) }
    var editing by remember(scope) { mutableStateOf(false) }

    LaunchedEffect(config, lifecycle, selected, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                refreshing = true
                failed = false
                try {
                    response = model.discoveryPicks(config, selected.sorted())
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    refreshing = false
                }
                if (failed || !response?.items.isNullOrEmpty()) break
                delay(15_000)
            } while (true)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PageTitle("Articles worth reading", "Discover new articles from a curated set of sources.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = { editing = true }, enabled = response != null) { Text("Choose interests") }
            TextButton(onClick = { refresh++ }, enabled = !refreshing) { Text("Refresh articles") }
        }
        when {
            failed && response == null -> Text("Could not load recommendations. Check your server and try again.")
            response == null -> Text("Loading recommendations…")
            response?.items.isNullOrEmpty() -> Text("No articles yet. Check again after your server has had time to poll its sources.")
        }
        if (failed && response != null) Text("Refresh failed. Showing the last recommendations.")
        response?.items.orEmpty().forEach { pick ->
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(pick.title, style = MaterialTheme.typography.titleMedium)
                    val details = listOfNotNull(pick.publisher, pick.publishedAt?.take(10))
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.labelMedium)
                    if (pick.matchedInterests.isNotEmpty()) {
                        Text(pick.matchedInterests.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    }
                    SourceLink(pick.url, "Read article")
                }
            }
        }
    }
    if (editing) {
        InterestDialog(response?.interests.orEmpty(), selected, onDismiss = { editing = false }) {
            selected = it
            preferences.edit().putStringSet(scope, it).apply()
            editing = false
        }
    }
}

@Composable
private fun InterestDialog(
    options: List<DiscoveryInterest>,
    selected: Set<String>,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    var pending by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose interests") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { option ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(option.id in pending, onCheckedChange = { checked ->
                            pending = if (checked) pending + option.id else pending - option.id
                        })
                        Text(option.label)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(pending) }) { Text("Save interests") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
