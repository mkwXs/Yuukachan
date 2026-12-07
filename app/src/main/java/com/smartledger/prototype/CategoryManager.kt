package com.smartledger.prototype

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val categoryCorner = RoundedCornerShape(10.dp)

@Composable
internal fun CategoryManager(
    direction: String,
    catalog: CategoryCatalog,
    onDirection: (String) -> Unit,
    onBack: (() -> Unit)?,
    onRetry: () -> Unit,
    onSave: suspend (String?, String, String, String) -> Unit,
) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable(direction) { mutableStateOf("") }
    var expandedGroup by rememberSaveable(direction) { mutableStateOf<String?>(null) }
    val ready = catalog as? CategoryCatalog.Ready
    if (onBack != null) BackHandler(enabled = editing == null, onBack = onBack)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onClick = onBack) { Text("返回") }
            Text(
                "分类管理",
                modifier = Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else 8.dp, end = 8.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            TextButton(onClick = { editing = "" }, enabled = ready != null) { Text("添加分类") }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LedgerChoiceChip(
                label = "支出分类",
                selected = direction == "EXPENSE",
                onClick = { onDirection("EXPENSE") },
            )
            LedgerChoiceChip(
                label = "收入分类",
                selected = direction == "INCOME",
                onClick = { onDirection("INCOME") },
            )
        }
        if (ready != null) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.take(CATEGORY_NAME_MAX_LENGTH) },
                label = { Text("搜索分类") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Box(Modifier.weight(1f)) {
            when (catalog) {
                CategoryCatalog.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                CategoryCatalog.Unavailable -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("无法读取本机分类", modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetry) { Text("重试") }
                }
                is CategoryCatalog.Ready -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val groups = groupLedgerCategories(catalog.categories.filter { it.type == direction }, query)
                    if (groups.isEmpty()) item { Text("没有匹配的分类", Modifier.padding(vertical = 16.dp)) }
                    groups.forEach { section ->
                        val group = section.group
                        val expanded = expandedGroup == group.id || query.isNotBlank()
                        item(key = "group:${group.id}") {
                            Surface(
                                onClick = { expandedGroup = if (expanded) null else group.id },
                                enabled = query.isBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                shape = categoryCorner,
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CategoryGlyph(group.icon, Modifier.size(22.dp))
                                    Text(group.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                    Text("${section.categories.size} 项 ${if (expanded) "▴" else "▾"}",
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        if (expanded) items(section.categories, key = { it.id }) { category ->
                            val glyphColor = when (category.icon) {
                                "food", "health", "heart" -> Color(0xFF1C86BD)
                                "transit", "business", "transfer" -> Color(0xFF128DA0)
                                "home", "shopping", "gift" -> Color(0xFF4C9BC8)
                                "salary", "bonus" -> Color(0xFF187E91)
                                else -> MaterialTheme.colorScheme.primary
                            }
                            Surface(
                                onClick = { editing = category.id },
                                modifier = Modifier.fillMaxWidth().padding(start = 12.dp),
                                shape = categoryCorner,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            ) {
                                Row(
                                    Modifier.heightIn(min = 54.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        Modifier.size(34.dp).background(glyphColor.copy(alpha = .12f), RoundedCornerShape(8.dp))
                                            .border(1.dp, glyphColor.copy(alpha = .28f), RoundedCornerShape(8.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CompositionLocalProvider(LocalContentColor provides glyphColor) {
                                            CategoryGlyph(category.icon, Modifier.size(21.dp))
                                        }
                                    }
                                    Text(
                                        category.name,
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "编辑",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = { editing = "" },
            enabled = ready != null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = categoryCorner,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        ) { Text("添加分类") }
    }

    val editingId = editing
    if (editingId != null) {
        val existing = ready?.categories?.firstOrNull { it.id == editingId }
        if (existing != null || editingId.isEmpty()) {
            CategoryEditDialog(existing, direction, onClose = { editing = null }, onSave = onSave)
        }
    }
}

@Composable
private fun CategoryEditDialog(
    existing: LedgerCategory?,
    direction: String,
    onClose: () -> Unit,
    onSave: suspend (String?, String, String, String) -> Unit,
) {
    var name by rememberSaveable(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var iconId by rememberSaveable(existing?.id) { mutableStateOf(existing?.icon ?: CategoryIcon.OTHER.id) }
    var saving by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val directionLabel = if (direction == "INCOME") "收入" else "支出"
    val busy = saving || importing
    val custom = isCustomCategoryIcon(iconId)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            importing = true
            error = null
            scope.launch {
                try {
                    iconId = importCategoryImage(resolver, uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (invalid: CategoryImageException) {
                    error = invalid.message
                } catch (_: Exception) {
                    error = "无法读取此图片，请重新选择。"
                } finally {
                    importing = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        shape = RoundedCornerShape(10.dp),
        title = { Text(if (existing == null) "新增${directionLabel}分类" else "编辑${directionLabel}分类") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        error = null
                    },
                    enabled = !busy,
                    singleLine = true,
                    label = { Text("分类名称") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = categoryCorner,
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (custom) CategoryGlyph(iconId, Modifier.size(26.dp))
                    val label = if (custom) "自定义图片" else CategoryIcon.fromId(iconId).label
                    Text(
                        "图标 · $label",
                        modifier = Modifier.weight(1f).padding(start = if (custom) 6.dp else 0.dp),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    OutlinedButton(
                        onClick = {
                            try {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            } catch (_: ActivityNotFoundException) {
                                error = "手机上无法打开图片选择器。"
                            }
                        },
                        enabled = !busy,
                        shape = categoryCorner,
                    ) {
                        Text(when {
                            importing -> "读取中…"
                            custom -> "更换图片"
                            else -> "选择图片"
                        })
                    }
                }
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CategoryIcon.entries.chunked(4).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            row.forEach { icon ->
                                val selected = icon.id == iconId
                                val scheme = MaterialTheme.colorScheme
                                Box(
                                    Modifier.weight(1f).heightIn(min = 49.dp).clip(categoryCorner)
                                        .background(if (selected) scheme.primaryContainer else scheme.surfaceContainer)
                                        .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, categoryCorner)
                                        .selectable(selected, enabled = !busy, role = Role.RadioButton) {
                                            iconId = icon.id
                                            error = null
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        CategoryGlyph(icon.id, Modifier.size(19.dp))
                                        Text(icon.label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && name.isNotBlank(),
                shape = categoryCorner,
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            onSave(existing?.id, direction, name, iconId)
                            onClose()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (invalid: CategoryWriteException) {
                            error = invalid.message
                        } catch (_: Exception) {
                            error = "无法保存分类，请重试。"
                        } finally {
                            saving = false
                        }
                    }
                },
            ) { Text(if (saving) "保存中…" else "保存") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !saving) { Text("取消") } },
    )
}

