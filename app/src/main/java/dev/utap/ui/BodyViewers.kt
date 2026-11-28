package dev.utap.ui

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.utap.data.*
import kotlinx.coroutines.Dispatchers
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
    if(fields.isEmpty()) SmallLabel("没有参数")
    fields.take(200).forEach {field ->
        Column(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            SelectionContainer {Text(field.name,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.primary)}
            SelectionContainer {Text(field.value,style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono))}
            HorizontalDivider(Modifier.padding(top=6.dp))
        }
    }
    if(fields.size>200) SmallLabel("预览前 200 个字段，可切换文本查看完整保留内容")
}

@Composable private fun JsonTree(text: String) {
    val root=remember(text) {runCatching {JSONTokener(text).nextValue()}.getOrNull()}
    if(root !is JSONObject && root !is JSONArray) {CodeBlock(text,"");return}
    var expanded by remember(text) {mutableStateOf(setOf("$"))}
    var copiedPath by remember {mutableStateOf("")}
    val clipboard = androidx.compose.ui.platform.LocalClipboard.current
    val scope = rememberCoroutineScope()
    data class RowData(val path: String,val name: String,val value: Any?,val depth: Int)
    fun collectDepth(value: Any?,path: String,depth: Int,maxDepth: Int,out: MutableSet<String>) {
        if(depth>maxDepth || out.size>=200) return
        when(value) {
            is JSONObject -> { out+=path; value.keys().asSequence().take(50).forEach {k -> collectDepth(value.opt(k),"$path/${k.replace("~","~0").replace("/","~1")}",depth+1,maxDepth,out)} }
            is JSONArray -> { out+=path; (0 until minOf(value.length(),50)).forEach {i -> collectDepth(value.opt(i),"$path/$i",depth+1,maxDepth,out)} }
        }
    }
    val rows=remember(text,expanded) {
        val rows=mutableListOf<RowData>()
        fun walk(value: Any?,name: String,path: String,depth: Int) {
            if(rows.size>=1000 || depth>24) return
            rows+=RowData(path,name,value,depth)
            if(path !in expanded) return
            when(value) {
                is JSONObject -> value.keys().asSequence().take(500).forEach {key ->walk(value.opt(key),key,"$path/${key.replace("~","~0").replace("/","~1")}",depth+1)}
                is JSONArray -> (0 until minOf(value.length(),500)).forEach {i ->walk(value.opt(i),"[$i]","$path/$i",depth+1)}
            }
        }
        walk(root,"root","$",0);rows
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        SmallLabel(if(copiedPath.isNotBlank()) "已复制值" else "JSON 树 · 点叶子复制值",Modifier.weight(1f))
        TextButton(onClick={val next=linkedSetOf("$"); collectDepth(root,"$",0,2,next); expanded=next}) {Text("展开 2 层")}
        TextButton(onClick={expanded=setOf("$")}) {Text("折叠")}
    }
    rows.forEach {r ->
        val branch=r.value is JSONObject || r.value is JSONArray
        val value=when(val v=r.value) {is JSONObject -> "{ ${v.length()} 个字段 }";is JSONArray -> "[ ${v.length()} 项 ]";is String -> JSONObject.quote(v);else ->v.toString()}
        Row(Modifier.fillMaxWidth().clickable {
            if(branch) expanded=if(r.path in expanded) expanded-r.path else expanded+r.path
            else {
                val raw = r.value?.toString().orEmpty()
                scope.launch {
                    clipboard.setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText(r.name,raw)))
                    copiedPath = r.path
                }
            }
        }.padding(start=(minOf(r.depth,8)*12).dp,top=6.dp,bottom=6.dp),verticalAlignment=Alignment.Top) {
            if(branch) Icon(if(r.path in expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,null,Modifier.size(18.dp)) else Spacer(Modifier.width(18.dp))
            SelectionContainer {Text("${r.name}: ${value.take(2000)}${if(value.length>2000) "…（切换文本查看）" else ""}",style=MaterialTheme.typography.bodySmall.copy(fontFamily=Mono),color=if(branch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)}
        }
    }
    if(rows.size>=1000) SmallLabel("树预览达到 1,000 个节点，可折叠节点或切换文本")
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
