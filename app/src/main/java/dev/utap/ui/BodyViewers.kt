package dev.utap.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.graphics.BitmapFactory
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream

@Composable fun StructuredBody(body: PreparedBody,headers: String,kind: BodyKind,text: String) {
    when(kind) {
        BodyKind.JSON -> JsonTree(text)
        BodyKind.FORM,BodyKind.MULTIPART -> {
            val fields=remember(body,headers,kind) {runCatching {if(kind==BodyKind.FORM) BodyPreview.parameters(body.text,BodyPreview.charset(headers)) else BodyPreview.multipart(body,headers)}.getOrNull()}
            if(fields==null) CodeBlock(text,"") else FieldList(fields)
        }
        BodyKind.IMAGE -> if(body.mime=="image/svg+xml" || body.text.trimStart().startsWith("<svg")) OfflineDocument(body.text,"image/svg+xml") else RasterPreview(body)
        BodyKind.HTML -> OfflineDocument(body.text,"text/html")
        else -> CodeBlock(text,"")
    }
}

@Composable fun FieldList(fields: List<BodyPreview.Field>) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        FieldRows(fields)
    }
}

@Composable internal fun FieldRows(fields: List<BodyPreview.Field>) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        if (fields.isEmpty()) SmallLabel("没有字段", Modifier.padding(vertical = 8.dp))
        fields.take(200).forEachIndexed { index, field ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
            SelectionContainer {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (field.name.isNotEmpty()) Text(field.name, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    Text(field.value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                }
            }
        }
        if (fields.size > 200) SmallLabel("仅预览前 200 项", Modifier.padding(vertical = 8.dp))
    }
}

private data class JsonRow(val path: String, val label: String, val value: Any?, val depth: Int)

private fun jsonSize(value: Any?) = when (value) {
    is JSONObject -> value.length()
    is JSONArray -> value.length()
    else -> 0
}

private fun jsonChildren(value: Any?): Sequence<Pair<String, Any?>> = when (value) {
    is JSONObject -> value.keys().asSequence().map { it to value.opt(it) }
    is JSONArray -> (0 until value.length()).asSequence().map { it.toString() to value.opt(it) }
    else -> emptySequence()
}

private fun childPath(path: String, key: String) = "$path/${key.replace("~", "~0").replace("/", "~1")}"

private fun expandTwoLevels(root: Any): Set<String> {
    val paths = mutableSetOf("$")
    fun collect(value: Any?, path: String, remaining: Int) {
        for ((key, child) in jsonChildren(value).take(500)) {
            if (paths.size >= 200) break
            if (jsonSize(child) == 0) continue
            val next = childPath(path, key)
            paths += next
            if (remaining > 1) collect(child, next, remaining - 1)
        }
    }
    collect(root, "$", 2)
    return paths
}

@Composable private fun JsonTree(text: String) {
    val root = remember(text) { runCatching { JSONTokener(text).nextValue() }.getOrNull() }
    if (root !is JSONObject && root !is JSONArray) {
        CodeBlock(text, "")
        return
    }
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var expanded by remember(text) { mutableStateOf(setOf("$")) }
    var copiedPath by remember(text) { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedPath) {
        if (copiedPath != null) {
            delay(1800)
            copiedPath = null
        }
    }
    val hasExpandableChildren = remember(root) { jsonChildren(root).take(500).any { jsonSize(it.second) > 0 } }
    val (rows, limited) = remember(root, expanded) {
        val visible = mutableListOf<JsonRow>()
        var limited = false
        fun visit(value: Any?, label: String, path: String, depth: Int) {
            visible.add(JsonRow(path, label, value, depth))
            if (path !in expanded || jsonSize(value) == 0) return
            if (jsonSize(value) > 500 || depth == 24) limited = true
            if (depth == 24) return
            for ((key, child) in jsonChildren(value).take(500)) {
                if (visible.size >= 1000) {
                    limited = true
                    break
                }
                visit(child, if (value is JSONArray) "[$key]" else key, childPath(path, key), depth + 1)
            }
        }
        visit(root, "$", "$", 0)
        visible to limited
    }
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            rows.forEach { row ->
                val open = row.path in expanded
                val branch = jsonSize(row.value) > 0
                val action = when {
                    !branch -> "复制值"
                    open -> "收起节点"
                    else -> "展开节点"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f).clickable(onClickLabel = action) {
                            if (branch) {
                                expanded = if (open) expanded - row.path else expanded + row.path
                            } else {
                                scope.launch {
                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(row.label, row.value.toString())))
                                    copiedPath = row.path
                                }
                            }
                        }.semantics {
                            if (branch) stateDescription = if (open) "已展开" else "已收起"
                        }.padding(start = (minOf(row.depth, 8) * 12).dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        if (branch) Icon(if (open) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null,
                            Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                        else Spacer(Modifier.width(18.dp))
                        JsonRowText(row)
                    }
                    if (copiedPath == row.path) {
                        Surface(color = colors.secondaryContainer, shape = MaterialTheme.shapes.small) {
                            Text("已复制", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (row.depth == 0 && hasExpandableChildren) {
                        TextButton(onClick = { expanded = expandTwoLevels(root) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("展开", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(onClick = { expanded = emptySet() }, enabled = open, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text("收起", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (limited) SmallLabel("树预览已达上限，可切换文本查看")
        }
    }
}

@Composable private fun JsonRowText(row: JsonRow) {
    val colors = MaterialTheme.colorScheme
    val styled = remember(row, colors.primary, colors.onSurface, colors.onSurfaceVariant) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.Medium)) { append(row.label) }
            append(": ")
            val value = when (val v = row.value) {
                is JSONObject -> "{ ${v.length()} }"
                is JSONArray -> "[ ${v.length()} ]"
                is String -> JSONObject.quote(v)
                else -> v.toString()
            }
            val ink = if (row.value is JSONObject || row.value is JSONArray) colors.onSurfaceVariant else colors.onSurface
            withStyle(SpanStyle(color = ink)) {
                append(value.take(2000))
                if (value.length > 2000) append("…（切换文本查看）")
            }
        }
    }
    Text(styled, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
}

@Composable private fun RasterPreview(body: PreparedBody) {
    var result by remember(body.bytes) {mutableStateOf<Pair<android.graphics.Bitmap?,String>?>(null)}
    LaunchedEffect(body.bytes) {
        result=withContext(Dispatchers.Default) {runCatching {
            val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(body.bytes,0,body.bytes.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0) {"图片头不完整或格式不支持"}
            var sample=1
            while(bounds.outWidth/sample>1600 || bounds.outHeight/sample>1600) sample*=2
            val bitmap=BitmapFactory.decodeByteArray(body.bytes,0,body.bytes.size,BitmapFactory.Options().apply {inSampleSize=sample}) ?: error("图片数据不完整")
            bitmap to "${bounds.outWidth} × ${bounds.outHeight}${if(body.mime=="image/gif") " · GIF 首帧" else ""}"
        }.getOrElse {null to (it.message ?: "无法显示图片")} }
    }
    result?.let {(bitmap,label) ->
        SmallLabel(label)
        if(bitmap==null) {Text("图片预览失败；可切换 Hex 检查保留数据。",style=MaterialTheme.typography.bodySmall);return@let}
        Image(bitmap.asImageBitmap(),"响应图片",Modifier.fillMaxWidth().height(280.dp).background(MaterialTheme.colorScheme.surfaceContainer),contentScale=ContentScale.Fit)
    } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** Render only captured bytes. No JavaScript, navigation, network, file or content access. */
@SuppressLint("SetJavaScriptEnabled")
@Composable private fun OfflineDocument(source: String,mime: String) {
    var render by remember(source) {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        SmallLabel(if(render) "离线显示 · 外部资源不加载" else "源码预览",Modifier.weight(1f))
        TextButton(onClick={render=!render}) {Text(if(render) "查看源码" else "离线渲染")}
    }
    if(!render) {CodeBlock(source,"");return}
    AndroidView(modifier=Modifier.fillMaxWidth().height(360.dp),factory={context ->
        WebView(context).apply {
            settings.javaScriptEnabled=false;settings.allowFileAccess=false;settings.allowContentAccess=false
            settings.blockNetworkLoads=true;settings.blockNetworkImage=true;settings.domStorageEnabled=false
            webViewClient=object: WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?,request: WebResourceRequest?)=true
                override fun shouldInterceptRequest(view: WebView?,request: WebResourceRequest?)=WebResourceResponse("text/plain","UTF-8",ByteArrayInputStream(byteArrayOf()))
            }
        }
    },update={web ->web.loadDataWithBaseURL("https://utap.invalid/",source,mime,"UTF-8",null)},onRelease={it.stopLoading();it.destroy()})
}
