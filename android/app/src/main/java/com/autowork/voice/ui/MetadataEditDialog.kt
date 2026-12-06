package com.autowork.voice.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.autowork.voice.data.model.RecordingEntity

@Composable
fun MetadataEditDialog(
    entity: RecordingEntity,
    onDismiss: () -> Unit,
    onConfirm: (title: String, tagsRaw: String, note: String) -> Unit,
) {
    var title by remember(entity.id) { mutableStateOf(entity.title) }
    var tags by remember(entity.id) { mutableStateOf(entity.tagsCsv) }
    var note by remember(entity.id) { mutableStateOf(entity.note) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("补充标题 / 标签 / 备注") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("标题（可选）") },
                    placeholder = { Text("如：Q4 产品架构评审") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("标签（逗号或空格分隔）") },
                    placeholder = { Text("会议, 访谈, 课程") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("备注（同步至 GitHub frontmatter）") },
                    placeholder = { Text("补充背景信息或待办提示…") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(title, tags, note) }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}
