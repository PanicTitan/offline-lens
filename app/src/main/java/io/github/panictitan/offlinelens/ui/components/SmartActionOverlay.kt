package io.github.panictitan.offlinelens.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.panictitan.offlinelens.R
import io.github.panictitan.offlinelens.domain.model.SmartActionCluster
import io.github.panictitan.offlinelens.domain.model.SmartActionItem
import io.github.panictitan.offlinelens.domain.model.SmartActionType
import io.github.panictitan.offlinelens.ui.AppLocaleHelper

/**
 * Horizontally scrollable strip of cohesive Material 3 pill chips docked neatly above the slim
 * bottom bar. Matches the tactile rounded aesthetic of the Copy All and Translate buttons while
 * keeping the photo canvas completely unobstructed.
 */
@Composable
fun SmartActionPillStrip(
    clusters: List<SmartActionCluster>,
    selectedType: SmartActionType?,
    onSelectCluster: (SmartActionType) -> Unit,
    modifier: Modifier = Modifier
) {
    if (clusters.isEmpty()) return

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(horizontal = 2.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("smart_action_pill_strip")
    ) {
        items(clusters, key = { it.type.name }) { cluster ->
            val isSelected = selectedType == cluster.type
            val itemCount = cluster.items.size
            val previewLabel = if (itemCount == 1) {
                cluster.items.first().displayValue
            } else {
                stringResource(AppLocaleHelper.smartActionTypeLabelRes(cluster.type))
            }

            Surface(
                onClick = { onSelectCluster(cluster.type) },
                shape = RoundedCornerShape(22.dp),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f)
                },
                contentColor = if (isSelected) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    }
                ),
                tonalElevation = if (isSelected) 6.dp else 4.dp,
                shadowElevation = 4.dp,
                modifier = Modifier
                    .height(44.dp)
                    .testTag("smart_action_pill_${cluster.type.name.lowercase()}")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp)
                ) {
                    Icon(
                        imageVector = smartActionIconVector(cluster.type),
                        contentDescription = stringResource(AppLocaleHelper.smartActionTypeLabelRes(cluster.type)),
                        tint = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(17.dp)
                    )
                    Text(
                        text = previewLabel,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 164.dp)
                    )
                    if (itemCount > 1) {
                        Surface(
                            shape = CircleShape,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (itemCount > 9) "9+" else itemCount.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Compact anchored Material 3 floating action card shown above the Smart Action pill strip when
 * the user taps any detected entity pill. Supports single-item and multi-item clusters with Copy
 * and zero-permission Android app launch.
 */
@Composable
fun SmartActionPopoverCard(
    cluster: SmartActionCluster,
    onExecutePrimaryAction: (SmartActionItem) -> Unit,
    onCopyItem: (SmartActionItem) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val typeTitle = stringResource(AppLocaleHelper.smartActionTypeLabelRes(cluster.type))
    val primaryActionLabel = stringResource(AppLocaleHelper.smartActionPrimaryVerbRes(cluster.type))

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.97f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        modifier = modifier
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .testTag("smart_action_popover_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = smartActionIconVector(cluster.type),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (cluster.items.size > 1) {
                            "$typeTitle (${cluster.items.size})"
                        } else {
                            typeTitle
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(44.dp)
                        .testTag("smart_action_popover_close")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                cluster.items.forEachIndexed { idx, item ->
                    if (idx > 0) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.displayValue,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!item.secondaryLabel.isNullOrBlank()) {
                                Text(
                                    text = item.secondaryLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        FilledTonalIconButton(
                            onClick = { onCopyItem(item) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("smart_action_copy_$idx")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = stringResource(R.string.label_qr_copy_short),
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        Button(
                            onClick = { onExecutePrimaryAction(item) },
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("smart_action_execute_$idx")
                        ) {
                            Icon(
                                imageVector = smartActionPrimaryIconVector(cluster.type),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = primaryActionLabel,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

fun smartActionIconVector(type: SmartActionType): ImageVector = when (type) {
    SmartActionType.WIFI -> Icons.Filled.Wifi
    SmartActionType.URL -> Icons.Filled.Link
    SmartActionType.PHONE -> Icons.Filled.Call
    SmartActionType.EMAIL -> Icons.Filled.Email
    SmartActionType.ADDRESS -> Icons.Filled.LocationOn
    SmartActionType.DATE -> Icons.Filled.Event
}

private fun smartActionPrimaryIconVector(type: SmartActionType): ImageVector = when (type) {
    SmartActionType.WIFI -> Icons.Filled.ContentCopy
    SmartActionType.URL -> Icons.AutoMirrored.Filled.OpenInNew
    SmartActionType.PHONE -> Icons.Filled.Call
    SmartActionType.EMAIL -> Icons.Filled.Email
    SmartActionType.ADDRESS -> Icons.Filled.LocationOn
    SmartActionType.DATE -> Icons.Filled.Event
}
