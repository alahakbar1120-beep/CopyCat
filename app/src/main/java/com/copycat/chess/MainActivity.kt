package com.copycat.chess

import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val Bg = Color(0xFF151515)
private val Surface = Color(0xFF20201F)
private val Raised = Color(0xFF2A2B27)
private val Lime = Color(0xFFB4E35C)
private val Muted = Color(0xFFAAAAA4)
private val Cream = Color(0xFFF0D9B5)
private val Danger = Color(0xFFFF7777)
private val Corners = RoundedCornerShape(22.dp)

private data class Replica(val name: String, val requestedGames: Int, val deep:Boolean=false)
private data class Control(val label: String, val name: String, val seconds: Int)
private val controls = listOf(Control("1+0","Bullet",60),Control("3+0","Blitz",180),Control("5+0","Blitz",300),Control("10+0","Rapid",600))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
        }
        immersive()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary=Lime,onPrimary=Bg,background=Bg,onBackground=Color.White,surface=Surface,onSurface=Color.White,surfaceVariant=Raised,onSurfaceVariant=Muted,error=Danger)) {
                CopyCat()
            }
        }
    }
    private fun immersive() {
        WindowInsetsControllerCompat(window,window.decorView).apply {
            systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus) immersive()
    }
}

private class Store(context: Context) {
    private val p=context.getSharedPreferences("copycat",Context.MODE_PRIVATE)
    fun replicas(): List<Replica> = runCatching {
        val a=JSONArray(p.getString("replicas","[]") ?: "[]")
        (0 until a.length()).map { i -> a.getJSONObject(i).let { Replica(it.getString("name"),it.optInt("games",100).coerceIn(20,500),it.optBoolean("deep",false)) } }.take(5)
    }.getOrDefault(emptyList())
    fun save(list: List<Replica>) {
        val a=JSONArray()
        list.take(5).forEach { a.put(JSONObject().put("name",it.name).put("games",it.requestedGames).put("deep",it.deep)) }
        p.edit().putString("replicas",a.toString()).apply()
    }
    var name: String
        get()=p.getString("name","Player") ?: "Player"
        set(v){p.edit().putString("name",v).apply()}
    var elo: Int
        get()=p.getInt("elo",700).coerceIn(100,3200)
        set(v){p.edit().putInt("elo",v.coerceIn(100,3200)).apply()}
    var avatar: String
        get()=p.getString("avatar","") ?: ""
        set(v){p.edit().putString("avatar",v).apply()}
    fun history(): List<String> = runCatching {
        val a=JSONArray(p.getString("history","[]") ?: "[]")
        (0 until a.length()).map{a.getString(it)}
    }.getOrDefault(emptyList())
    fun saveGame(pgn:String) {
        if(history().firstOrNull()==pgn)return
        val a=JSONArray();(listOf(pgn)+history()).take(100).forEach{a.put(it)}
        p.edit().putString("history",a.toString()).apply()
    }
    var pieceSet:String
        get()=p.getString("pieces","chessnut")?:"chessnut"
        set(v){p.edit().putString("pieces",v).apply()}
    var boardTheme:String
        get()=p.getString("board_theme","Classic")?:"Classic"
        set(v){p.edit().putString("board_theme",v).apply()}
    var sound: Boolean
        get()=p.getBoolean("sound",true)
        set(v){p.edit().putBoolean("sound",v).apply()}
}

@Composable private fun CopyCat() {
    val context=LocalContext.current
    val store=remember { Store(context.applicationContext) }
    var replicas by remember { mutableStateOf(store.replicas()) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var modal by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var control by rememberSaveable { mutableIntStateOf(1) }
    var side by rememberSaveable { mutableStateOf("Random") }
    var game by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf(store.name) }
    var elo by remember { mutableIntStateOf(store.elo) }
    var eloDraft by remember { mutableStateOf(store.elo.toString()) }
    var avatar by remember { mutableStateOf(store.avatar) }
    var sound by remember { mutableStateOf(store.sound) }
    var pieceSet by remember { mutableStateOf(store.pieceSet) }
    var boardTheme by remember { mutableStateOf(store.boardTheme) }
    var history by remember { mutableStateOf(store.history()) }
    var styles by remember { mutableStateOf<Map<String,ReplicaStyle>>(emptyMap()) }
    var jobs by remember { mutableStateOf<Map<String,androidx.work.WorkInfo>>(emptyMap()) }
    LaunchedEffect(replicas) {
        val cached=mutableMapOf<String,Pair<Long,ReplicaStyle?>>()
        while(true) {
            val data=withContext(Dispatchers.IO){
                val wm=androidx.work.WorkManager.getInstance(context)
                val s=replicas.mapNotNull{r->
                    val modified=ReplicaStyle.file(context,r.name).lastModified()
                    val old=cached[r.name]
                    val style=if(old!=null&&old.first==modified)old.second else ReplicaStyle.read(context,r.name).also{cached[r.name]=modified to it}
                    style?.let{r.name to it}
                }.toMap()
                val j=replicas.mapNotNull{r->
                    val all=runCatching{wm.getWorkInfosForUniqueWork(ReplicaWorker.workName(r.name)).get()}.getOrDefault(emptyList())
                    (all.firstOrNull{!it.state.isFinished}?:all.lastOrNull())?.let{r.name to it}
                }.toMap()
                s to j
            }
            styles=data.first;jobs=data.second;kotlinx.coroutines.delay(if(jobs.values.any{!it.state.isFinished})1000L else 2500L)
        }
    }
    val active=replicas.find { it.name==selected }
    val activeStyle=styles[selected]
    val needsRefresh=activeStyle!=null&&activeStyle.schema<4
    val activeBucket=activeStyle?.buckets?.get(controls[control].seconds)
    val job=jobs[selected]
    val busy=job?.state?.isFinished==false
    fun replace(list: List<Replica>) { replicas=list; store.save(list) }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri!=null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            avatar=uri.toString(); store.avatar=avatar
        }
    }
    BackHandler(game || modal.isNotEmpty() || tab!=0) {
        when { game -> game=false; modal=="delete" -> modal="replica"; modal.isNotEmpty() -> modal=""; else -> tab=0 }
    }
    Box(Modifier.fillMaxSize().background(Bg).windowInsetsPadding(WindowInsets.displayCutout).imePadding()) {
        AnimatedContent(targetState=game,transitionSpec={ (fadeIn(tween(180))+slideInHorizontally(tween(220)){it/12}) togetherWith (fadeOut(tween(120))+slideOutHorizontally(tween(180)){-it/12}) },label="game route") { playing ->
            if(playing && active!=null) BoardGame(active.name,controls[control].seconds,controls[control].label,side,player.trim().ifBlank{"Player"},elo,avatar,sound,activeBucket,activeStyle?.avatar.orEmpty(),pieceSet,boardTheme,{ n,u,s -> Avatar(n,u,s) },{ pgn -> store.saveGame(pgn);history=store.history() }){game=false}
            else Column(Modifier.fillMaxSize().padding(horizontal=22.dp)) {
                Row(Modifier.fillMaxWidth().padding(top=20.dp,bottom=14.dp),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("CopyCat",fontSize=34.sp,fontWeight=FontWeight.Black,letterSpacing=(-1.5).sp)
                        Text("Play against anyone.",color=Muted,fontSize=13.sp)
                    }
                    IconButton(onClick={modal="settings"},modifier=Modifier.size(52.dp).clip(CircleShape).background(Surface)){Icon(Icons.Rounded.Settings,"Settings")}
                }
                AnimatedContent(targetState=tab,transitionSpec={ (fadeIn(tween(180))+slideInHorizontally(tween(200)){it/16}) togetherWith fadeOut(tween(120)) },modifier=Modifier.weight(1f),label="tabs") { current ->
                    when(current) {
                        0 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            Row(Modifier.fillMaxWidth().padding(top=12.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text("Replicas",fontSize=25.sp,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                                Text("${replicas.size} / 5",color=Muted,fontSize=15.sp)
                            }
                            if(replicas.isEmpty()) Column(Modifier.fillMaxWidth().clip(Corners).background(Surface).padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Rounded.Groups,null,tint=Lime,modifier=Modifier.size(40.dp))
                                Text("Your first opponent",fontSize=23.sp,fontWeight=FontWeight.Bold)
                                Text("Create a replica from a Chess.com username. Recent games are analyzed separately for each time control.",color=Muted,lineHeight=20.sp)
                            }
                            replicas.forEach { replica ->
                                Row(Modifier.fillMaxWidth().clip(Corners).background(Surface).clickable {selected=replica.name;control=1;side="Random";modal="replica"}.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                                    Avatar(replica.name,styles[replica.name]?.avatar.orEmpty(),52)
                                    Column(Modifier.weight(1f)) {
                                        Text(replica.name,fontSize=19.sp,fontWeight=FontWeight.SemiBold,maxLines=1)
                                        Text(styles[replica.name]?.let{"${it.count} analyzed games"} ?: if(jobs[replica.name]?.state?.isFinished==false)"Analyzing…" else "Not analyzed · ${replica.requestedGames} requested",color=Muted,fontSize=13.sp)
                                    }
                                    Icon(Icons.Rounded.ChevronRight,"Open profile",tint=Muted)
                                }
                            }
                            Button(onClick={modal="add"},enabled=replicas.size<5,modifier=Modifier.fillMaxWidth().height(60.dp),shape=Corners) {
                                Icon(Icons.Rounded.Add,null);Spacer(Modifier.width(10.dp));Text("Create replica",fontSize=17.sp,fontWeight=FontWeight.Bold)
                            }
                            if(replicas.size>=5) Text("Profile limit reached. Delete a replica to add another.",color=Muted,fontSize=13.sp)
                            Spacer(Modifier.height(12.dp))
                        }
                        1 -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top=16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                            Text("History",fontSize=26.sp,fontWeight=FontWeight.Bold)
                            if(history.isEmpty()) EmptyCard("No games yet","Completed games and PGN exports will appear here.",Icons.Rounded.History)
                            history.forEach { pgn ->
                                val tags=pgn.lineSequence().takeWhile{it.startsWith("[")}.toList()
                                fun tag(key:String)=tags.firstOrNull{it.startsWith("[$key ")}?.substringAfter('"')?.substringBeforeLast('"') ?: "—"
                                Row(Modifier.fillMaxWidth().clip(Corners).background(Surface).padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f)){Text(tag("White")+" vs "+tag("Black"),fontWeight=FontWeight.Bold,maxLines=1);Text(tag("Result")+" · "+tag("Date"),color=Muted,fontSize=13.sp)}
                                    IconButton(onClick={
                                        val cb=context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                        cb.setPrimaryClip(android.content.ClipData.newPlainText("PGN",pgn))
                                        android.widget.Toast.makeText(context,"PGN copied",android.widget.Toast.LENGTH_SHORT).show()
                                    }){Icon(Icons.Rounded.ContentCopy,"Copy PGN")}
                                }
                            }
                        }
                        else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                            Text("Your profile",fontSize=26.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(top=14.dp))
                            Row(Modifier.fillMaxWidth().clip(Corners).background(Surface).padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
                                Avatar(player,avatar,66)
                                Column(Modifier.weight(1f)) {Text("$player ($elo)",fontSize=20.sp,fontWeight=FontWeight.Bold);Text("Player profile",color=Muted)}
                                IconButton(onClick={picker.launch(arrayOf("image/*"))}){Icon(Icons.Rounded.Edit,"Choose avatar")}
                            }
                            if(avatar.isNotBlank()) TextButton(onClick={avatar="";store.avatar=""}){Text("Remove avatar")}
                            OutlinedTextField(value=player,onValueChange={if(it.length<=32){player=it;store.name=it.trim().ifBlank{"Player"}}},label={Text("Display name")},singleLine=true,modifier=Modifier.fillMaxWidth(),shape=Corners)
                            Text("Your displayed Chess.com Elo",color=Muted)
                            Text(elo.toString(),fontSize=34.sp,fontWeight=FontWeight.Black,color=Lime)
                            Slider(value=elo.toFloat(),onValueChange={elo=it.toInt();eloDraft=elo.toString();store.elo=elo},valueRange=100f..3200f)
                            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("100",color=Muted);Text("3200",color=Muted)}
                            OutlinedTextField(value=eloDraft,onValueChange={v->if(v.length<=4 && v.all{it.isDigit()}){eloDraft=v;v.toIntOrNull()?.let{if(it in 100..3200){elo=it;store.elo=it}}}},label={Text("Elo (100–3200)")},isError=eloDraft.toIntOrNull()?.let{it !in 100..3200} ?: true,singleLine=true,keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Number),modifier=Modifier.fillMaxWidth(),shape=Corners)
                            Text("Your rating is manually set. Replica ratings will be estimated after analysis.",color=Muted,fontSize=13.sp)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top=8.dp,bottom=12.dp).clip(Corners).background(Surface).padding(6.dp),horizontalArrangement=Arrangement.SpaceEvenly) {
                    val labels=listOf("Replicas","History","Profile")
                    val icons=listOf(Icons.Rounded.Groups,Icons.Rounded.History,Icons.Rounded.Person)
                    labels.forEachIndexed { i,label ->
                        val tint=if(tab==i)Lime else Muted
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(if(tab==i)Raised else Surface).clickable{tab=i}.padding(vertical=10.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                            Icon(icons[i],null,tint=tint,modifier=Modifier.size(25.dp));Spacer(Modifier.height(5.dp));Text(label,color=tint,fontSize=12.sp,fontWeight=FontWeight.Medium)
                        }
                    }
                }
            }
        }
        AnimatedVisibility(visible=modal.isNotEmpty()&&!game,enter=fadeIn(tween(160)),exit=fadeOut(tween(150)),modifier=Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.65f)).clickable {modal=""})
        }
        AnimatedVisibility(visible=modal.isNotEmpty()&&!game,enter=slideInVertically(tween(240,easing=FastOutSlowInEasing)){it}+fadeIn(),exit=slideOutVertically(tween(200)){it}+fadeOut(),modifier=Modifier.align(Alignment.BottomCenter)) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=30.dp,topEnd=30.dp)).background(Surface).heightIn(max=650.dp).verticalScroll(rememberScrollState()).padding(22.dp),verticalArrangement=Arrangement.spacedBy(13.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(38.dp,4.dp).clip(CircleShape).background(Muted.copy(alpha=.4f)))
                when(modal) {
                    "add" -> AddReplica(replicas, jobs.values.filter{it.state==androidx.work.WorkInfo.State.SUCCEEDED}.mapNotNull{info->val n=info.outputData.getInt("count",0);val ms=info.outputData.getLong("elapsed",0L);if(n>0&&ms>0)ms.toDouble()/n else null}) { name,count,deep -> replace(replicas+Replica(name,count,deep));ReplicaWorker.enqueue(context,name,count,deep);modal="" }
                    "replica" -> if(active!=null) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
                            Avatar(active.name,activeStyle?.avatar.orEmpty(),58);Column(Modifier.weight(1f)){Text(active.name,fontSize=24.sp,fontWeight=FontWeight.Bold);Text(activeBucket?.botRating?.let{"Estimated bot rating: ~$it"} ?: "No rating data",color=Muted)}
                            IconButton(onClick={modal=""}){Icon(Icons.Rounded.Close,"Close")}
                        }
                        Text("Time control",fontWeight=FontWeight.SemiBold)
                        Controls(control){control=it}
                        Text("Your color",fontWeight=FontWeight.SemiBold)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("White","Random","Black").forEach { s->FilterChip(selected=side==s,onClick={side=s},label={Text(s)},modifier=Modifier.weight(1f)) }}
                        if(busy){
                            val done=job?.progress?.getInt("done",0)?:0
                            val total=(job?.progress?.getInt("total",active.requestedGames)?:active.requestedGames).coerceAtLeast(1)
                            LinearProgressIndicator(progress={ (done.toFloat()/total).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
                            Text((job?.progress?.getString("stage")?:"Queued")+" · $done/$total",color=Muted)
                            TextButton(onClick={ReplicaWorker.cancel(context,active.name)}){Text("Cancel analysis")}
                        }else{
                            if(job?.state==androidx.work.WorkInfo.State.FAILED)Text(job.outputData.getString("error")?:"Analysis failed",color=Danger)
                            Row(Modifier.fillMaxWidth().clickable{replace(replicas.map{if(it.name==active.name)it.copy(deep=!it.deep) else it})},verticalAlignment=Alignment.CenterVertically){Checkbox(checked=active.deep,onCheckedChange={v->replace(replicas.map{if(it.name==active.name)it.copy(deep=v) else it})});Column{Text("Deep analysis",fontWeight=FontWeight.Bold);Text("More positions · slower · better evidence",color=Muted,fontSize=12.sp)}}
                            OutlinedButton(onClick={ReplicaWorker.enqueue(context,active.name,active.requestedGames,active.deep)},modifier=Modifier.fillMaxWidth()){Text(if(activeStyle==null)"Analyze games" else "Refresh analysis")}
                        }
                        if(job?.state==androidx.work.WorkInfo.State.SUCCEEDED){
                            val info=job.outputData
                            if(!info.getBoolean("maia",false))Text("Maia unavailable: "+(info.getString("maiaError")?.ifBlank{"Runtime check failed"}?:"Runtime check failed"),color=Danger,fontSize=12.sp)
                            if(!info.getBoolean("stockfish",false))Text("Stockfish analysis unavailable",color=Danger,fontSize=12.sp)
                            val elapsed=info.getLong("elapsed",0L)
                            if(elapsed>0)Text("Analysis time: "+(elapsed/60000)+"m "+(elapsed/1000%60)+"s",color=Muted,fontSize=12.sp)
                        }
                        activeStyle?.let{Text("${activeBucket?.games?:0} games for ${controls[control].label} · ${activeBucket?.times?.values?.sumOf{v->v.size}?:0} clock samples",color=Muted,fontSize=13.sp)}
                        if(needsRefresh)Text("Profile format changed. Refresh analysis before playing.",color=Danger,fontSize=13.sp)
                        Button(onClick={game=true;modal=""},enabled=!needsRefresh&&!busy,modifier=Modifier.fillMaxWidth().height(58.dp),shape=Corners){Text(if((activeBucket?.games?:0)>0)"Play replica" else "Play practice game",fontWeight=FontWeight.Bold,fontSize=17.sp)}
                        if((activeBucket?.tested?:0)>0){
                            val b=activeBucket!!
                            Text("Held-out move prediction: "+(100*b.hits/b.tested)+"% · Maia "+(100*b.baselineHits/b.tested)+"% · "+b.tested+" positions",color=Muted,fontSize=12.sp)
                        }
                        if((activeBucket?.losses?.values?.sumOf{it.size}?:0)>0){
                            val losses=activeBucket!!.losses.values.flatten()
                            Text("Stockfish samples: "+losses.size+" · mean "+losses.average().toInt()+" cp",color=Muted,fontSize=12.sp)
                            Text("Context groups: "+activeBucket!!.contextualLosses.size+" · rated games: "+activeBucket!!.performanceGames.size,color=Muted,fontSize=12.sp)
                        }
                        Text("Bot rating is a rough local estimate, not an official Chess.com conversion. Human target: "+(activeBucket?.conditioningRating?.toString()?:"—")+".",color=Muted,fontSize=12.sp)
                        TextButton(onClick={modal="delete"},modifier=Modifier.fillMaxWidth()){Icon(Icons.Rounded.Delete,null,tint=Danger);Spacer(Modifier.width(8.dp));Text("Delete profile",color=Danger)}
                    }
                    "delete" -> {
                        Text("Delete replica?",fontSize=24.sp,fontWeight=FontWeight.Bold)
                        Text("Remove $selected and its local profile. This cannot be undone.",color=Muted)
                        Button(onClick={ReplicaWorker.cancel(context,selected);ReplicaStyle.file(context,selected).delete();java.io.File(context.filesDir,"avatar_"+profileKey(selected)+".png").delete();replace(replicas.filterNot{it.name==selected});selected="";modal=""},colors=ButtonDefaults.buttonColors(containerColor=Danger,contentColor=Bg),modifier=Modifier.fillMaxWidth().height(54.dp),shape=Corners){Text("Delete")}
                        OutlinedButton(onClick={modal="replica"},modifier=Modifier.fillMaxWidth().height(52.dp),shape=Corners){Text("Cancel")}
                    }
                    "settings" -> {
                        Text("Settings",fontSize=25.sp,fontWeight=FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Move sounds");Text("Move, capture, castle and check",color=Muted,fontSize=12.sp)};Switch(checked=sound,onCheckedChange={sound=it;store.sound=it})}
                        Text("Board",fontWeight=FontWeight.SemiBold)
                        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){boardThemes.forEach{t->FilterChip(selected=boardTheme==t,onClick={boardTheme=t;store.boardTheme=t},label={Text(t)})}}
                        Text("Pieces",fontWeight=FontWeight.SemiBold)
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){pieceSets.forEach{t->FilterChip(selected=pieceSet==t,onClick={pieceSet=t;store.pieceSet=t},label={Text(if(t=="chessnut")"Chessnut" else "Cburnett")})}}
                        Text("Appearance · Dark / Lime",color=Muted)
                        Text("CopyCat 0.9.0 · Deep replica",color=Muted,fontSize=13.sp)
                        Button(onClick={modal=""},modifier=Modifier.fillMaxWidth().height(54.dp),shape=Corners){Text("Done")}
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}

@Composable private fun AddReplica(existing: List<Replica>,benchmarks:List<Double>,onAdd:(String,Int,Boolean)->Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var count by rememberSaveable { mutableIntStateOf(100) }
    var deep by rememberSaveable { mutableStateOf(false) }
    val normalized=name.trim()
    val duplicate=existing.any{it.name.equals(normalized,true)}
    val valid=normalized.matches(Regex("[A-Za-z0-9_-]{1,32}"))
    Text("Create replica",fontSize=26.sp,fontWeight=FontWeight.Bold)
    Text("Add a Chess.com player.",color=Muted)
    OutlinedTextField(value=name,onValueChange={if(it.length<=32)name=it},label={Text("Chess.com username")},singleLine=true,isError=duplicate,modifier=Modifier.fillMaxWidth(),shape=Corners)
    if(duplicate)Text("This player already has a profile.",color=Danger,fontSize=13.sp)
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Text("Games to analyze",modifier=Modifier.weight(1f));Text(count.toString(),color=Lime,fontSize=28.sp,fontWeight=FontWeight.Bold)}
    Slider(value=count.toFloat(),onValueChange={count=(kotlin.math.round(it/10).toInt()*10).coerceIn(20,500)},valueRange=20f..500f,steps=47)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("20",color=Muted);Text("500",color=Muted)}
    Row(Modifier.fillMaxWidth().clip(Corners).background(Raised).clickable{deep=!deep}.padding(8.dp),verticalAlignment=Alignment.CenterVertically){Checkbox(checked=deep,onCheckedChange={deep=it});Column{Text("Deep",fontWeight=FontWeight.Bold);Text("More detailed analysis · takes longer",color=Muted,fontSize=12.sp)}}
    val estimate=if(deep)null else benchmarks.takeIf{it.isNotEmpty()}?.average()?.let{ kotlin.math.ceil(it*count/60000).toInt().coerceAtLeast(1) }
    Text(if(deep)"Deep can take considerably longer; depends on device and archive" else if(estimate!=null)"Approx. $estimate min · based on previous analyses" else "Time estimate available after first analysis",color=Muted,fontSize=13.sp)
    Text("Similarity: measured after analysis",color=Muted,fontSize=13.sp)
    Button(onClick={onAdd(normalized,count,deep)},enabled=valid&&!duplicate&&existing.size<5,modifier=Modifier.fillMaxWidth().height(58.dp),shape=Corners){Text("Create profile",fontSize=17.sp,fontWeight=FontWeight.Bold)}
}

@Composable private fun Controls(selected:Int,onSelect:(Int)->Unit) {
    Column(verticalArrangement=Arrangement.spacedBy(9.dp)) {
        for(row in 0..1) Row(horizontalArrangement=Arrangement.spacedBy(9.dp)) {
            for(col in 0..1) {
                val i=row*2+col;val c=controls[i];val on=i==selected
                val fill by animateColorAsState(if(on)Color(0xFF303B25) else Raised,tween(180),label="control fill")
                Column(Modifier.weight(1f).clip(RoundedCornerShape(18.dp)).background(fill).border(1.dp,if(on)Lime else Color.Transparent,RoundedCornerShape(18.dp)).clickable{onSelect(i)}.padding(13.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    Text(c.label,fontSize=24.sp,fontWeight=FontWeight.Bold,color=if(on)Lime else Color.White)
                    Text(c.name,color=Muted,fontSize=12.sp)
                }
            }
        }
    }
}

@Composable private fun Avatar(name:String,uri:String,size:Int) {
    val context=LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue=null,key1=uri) {
        value=null
        if(uri.isNotBlank())value=withContext(Dispatchers.IO){
            runCatching {
                val u=Uri.parse(uri)
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                context.contentResolver.openInputStream(u)?.use{BitmapFactory.decodeStream(it,null,bounds)}
                var sample=1
                while(maxOf(bounds.outWidth,bounds.outHeight)/sample>512)sample*=2
                context.contentResolver.openInputStream(u)?.use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})}?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(size.dp).clip(CircleShape).background(Cream),contentAlignment=Alignment.Center){
        val img=bitmap
        if(img!=null)Image(img,"Profile avatar",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Text(name.take(1).uppercase().ifBlank{"?"},color=Bg,fontSize=(size*.42).sp,fontWeight=FontWeight.Black)
    }
}
@Composable private fun EmptyCard(title:String,subtitle:String,icon:androidx.compose.ui.graphics.vector.ImageVector){
    Column(Modifier.fillMaxWidth().clip(Corners).background(Surface).padding(24.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){Icon(icon,null,tint=Lime,modifier=Modifier.size(38.dp));Text(title,fontSize=23.sp,fontWeight=FontWeight.Bold);Text(subtitle,color=Muted)}
}
