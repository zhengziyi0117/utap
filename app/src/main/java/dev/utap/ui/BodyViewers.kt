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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.utap.R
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
        if (fields.isEmpty()) SmallLabel(stringResource(R.string.viewer_no_fields), Modifier.padding(vertical = 8.dp))
        fields.take(200).forEachIndexed { index, field ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
            SelectionContainer {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (field.name.isNotEmpty()) Text(field.name, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                    Text(field.value, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
                }
            }
        }
        if (fields.size > 200) SmallLabel(stringResource(R.string.viewer_fields_limit), Modifier.padding(vertical = 8.dp))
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
    val copyValLabel = stringResource(R.string.viewer_copy_value)
    val collapseNodeLabel = stringResource(R.string.viewer_collapse_node)
    val expandNodeLabel = stringResource(R.string.viewer_expand_node)
    val expandedState = stringResource(R.string.action_expanded)
    val collapsedState = stringResource(R.string.action_collapsed)
    Surface(color = colors.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            rows.forEach { row ->
                val open = row.path in expanded
                val branch = jsonSize(row.value) > 0
                val action = when {
                    !branch -> copyValLabel
                    open -> collapseNodeLabel
                    else -> expandNodeLabel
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
                            if (branch) stateDescription = if (open) expandedState else collapsedState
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
                            Text(stringResource(R.string.action_copied), Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (row.depth == 0 && hasExpandableChildren) {
                        TextButton(onClick = { expanded = expandTwoLevels(root) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.action_expand), style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(onClick = { expanded = emptySet() }, enabled = open, contentPadding = PaddingValues(horizontal = 8.dp)) {
                            Text(stringResource(R.string.action_collapse), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            if (limited) SmallLabel(stringResource(R.string.viewer_tree_limit))
        }
    }
}

@Composable private fun JsonRowText(row: JsonRow) {
    val colors = MaterialTheme.colorScheme
    val truncatedHint = stringResource(R.string.viewer_value_truncated)
    val styled = remember(row, colors.primary, colors.onSurface, colors.onSurfaceVariant, truncatedHint) {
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
                if (value.length > 2000) append(truncatedHint)
            }
        }
    }
    Text(styled, style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono))
}

@Composable private fun RasterPreview(body: PreparedBody) {
    val context = LocalContext.current
    var result by remember(body.bytes) {mutableStateOf<Pair<android.graphics.Bitmap?,String>?>(null)}
    LaunchedEffect(body.bytes) {
        result=withContext(Dispatchers.Default) {runCatching {
            val bounds=BitmapFactory.Options().apply {inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(body.bytes,0,body.bytes.size,bounds)
            require(bounds.outWidth>0 && bounds.outHeight>0) { context.getString(R.string.viewer_img_bad_header) }
            var sample=1
            while(bounds.outWidth/sample>1600 || bounds.outHeight/sample>1600) sample*=2
            val bitmap=BitmapFactory.decodeByteArray(body.bytes,0,body.bytes.size,BitmapFactory.Options().apply {inSampleSize=sample}) ?: error(context.getString(R.string.viewer_img_incomplete))
            bitmap to "${bounds.outWidth} × ${bounds.outHeight}${if(body.mime=="image/gif") context.getString(R.string.viewer_img_gif_frame) else ""}"
        }.getOrElse {null to (it.message ?: context.getString(R.string.viewer_img_error))} }
    }
    result?.let {(bitmap,label) ->
        SmallLabel(label)
        if(bitmap==null) {Text(stringResource(R.string.viewer_img_fail_hint),style=MaterialTheme.typography.bodySmall);return@let}
        Image(bitmap.asImageBitmap(),stringResource(R.string.viewer_img_desc),Modifier.fillMaxWidth().height(280.dp).background(MaterialTheme.colorScheme.surfaceContainer),contentScale=ContentScale.Fit)
    } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
}

/** Render only captured bytes. No JavaScript, navigation, network, file or content access. */
@SuppressLint("SetJavaScriptEnabled")
@Composable private fun OfflineDocument(source: String,mime: String) {
    var render by remember(source, mime) {mutableStateOf(false)}
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        SmallLabel(stringResource(if(render) R.string.viewer_offline_on else R.string.viewer_offline_off),Modifier.weight(1f))
        TextButton(onClick={render=!render}) {Text(stringResource(if(render) R.string.viewer_view_source else R.string.viewer_render_offline))}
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
            loadDataWithBaseURL("https://utap.invalid/", source, mime, "UTF-8", null)
        }
    },onRelease={it.stopLoading();it.destroy()})
}
