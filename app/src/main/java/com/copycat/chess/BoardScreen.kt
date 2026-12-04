package com.copycat.chess

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Paint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import com.github.bhlangonijr.chesslib.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlin.math.*
import kotlin.random.Random
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

private val green=Color(0xFFB4E35C)
private val dark=Color(0xFF151515)
private val panel=Color(0xFF252622)
private val pale=Color(0xFFF0D9B5)
private val brown=Color(0xFFB58863)
internal val pieceSets=listOf("chessnut","cburnett")
internal val boardThemes=listOf("Classic","Icy Sea","Olive")
private val glyphs=mapOf("KING" to "♚","QUEEN" to "♛","ROOK" to "♜","BISHOP" to "♝","KNIGHT" to "♞","PAWN" to "♟")

// Original short percussive PCM effects. No network or unlicensed audio needed.
private class BoardAudio(context:Context){
    private val pool=SoundPool.Builder().setMaxStreams(3).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private val ids=mutableMapOf<String,Int>()
    init{
        listOf("move","capture","castle","check").forEachIndexed{i,key->
            val rate=22050;val n=rate/5;val random=Random(827+i)
            val buf=ByteBuffer.allocate(44+n*2).order(ByteOrder.LITTLE_ENDIAN)
            fun ascii(s:String){buf.put(s.toByteArray(Charsets.US_ASCII))}
            ascii("RIFF");buf.putInt(36+n*2);ascii("WAVE");ascii("fmt ");buf.putInt(16);buf.putShort(1.toShort());buf.putShort(1.toShort());buf.putInt(rate);buf.putInt(rate*2);buf.putShort(2.toShort());buf.putShort(16.toShort());ascii("data");buf.putInt(n*2)
            for(j in 0 until n){
                val t=j.toDouble()/rate
                fun strike(at:Double,f:Double):Double {
                    val d=t-at
                    if(d<0)return 0.0
                    return exp(-d*75)*(sin(2*PI*f*d)*.65+(random.nextDouble()*2-1)*.35)
                }
                val wave=when(key){"capture"->strike(0.0,240.0)+.35*strike(.032,190.0);"castle"->strike(0.0,350.0)+.7*strike(.065,290.0);"check"->strike(0.0,430.0)+.55*strike(.05,680.0);else->strike(0.0,310.0)}
                buf.putShort((wave.coerceIn(-1.0,1.0)*19000).toInt().toShort())
            }
            val f=File(context.cacheDir,"copycat_$key.wav")
            runCatching {f.writeBytes(buf.array());ids[key]=pool.load(f.absolutePath,1)}
        }
    }
    fun play(key:String){ids[key]?.let{pool.play(it,.75f,.75f,1,0,1f)}}
    fun release(){pool.release()}
}

@Composable internal fun BoardGame(opponent:String,seconds:Int,control:String,side:String,player:String,elo:Int,avatar:String,sound:Boolean,style:StyleBucket?,opponentAvatar:String,pieceSet:String,boardTheme:String,
                                  avatarView:@Composable (String,String,Int)->Unit,onFinished:(String)->Unit,onBack:()->Unit){
    val context=LocalContext.current
    val frozenStyle=remember{style}
    var ready by remember{mutableStateOf(false)}
    var engine by remember{mutableStateOf<MaiaEngine?>(null)}
    var evaluator by remember{mutableStateOf<Stockfish?>(null)}
    LaunchedEffect(Unit){
        var opened:MaiaEngine?=null
        var fish:Stockfish?=null
        try{
            if(MaiaEngine.file(context).exists()){
                opened=withContext(Dispatchers.IO){runCatching{MaiaEngine.open(context)}.getOrNull()}
            }
            fish=withContext(Dispatchers.IO){runCatching{Stockfish.open(context)}.getOrNull()}
            engine=opened;evaluator=fish;ready=true
            awaitCancellation()
        }finally{withContext(NonCancellable+Dispatchers.IO){opened?.close();fish?.close()}}
    }
    if(!ready){
        Box(Modifier.fillMaxSize().background(dark),contentAlignment=Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){CircularProgressIndicator(color=green);Spacer(Modifier.height(16.dp));Text("Preparing opponent")}}
        androidx.activity.compose.BackHandler{onBack()}
    }else BoardGameContent(opponent,seconds,control,side,player,elo,avatar,sound,frozenStyle,engine,evaluator,opponentAvatar,pieceSet,boardTheme,avatarView,onFinished,onBack)
}

@Composable private fun BoardGameContent(opponent:String,seconds:Int,control:String,side:String,player:String,elo:Int,avatar:String,sound:Boolean,style:StyleBucket?,engine:MaiaEngine?,evaluator:Stockfish?,opponentAvatar:String,pieceSet:String,boardTheme:String,
                                  avatarView:@Composable (String,String,Int)->Unit,onFinished:(String)->Unit,onBack:()->Unit){
    val context=LocalContext.current
    val human=remember {when(side){"White"->Side.WHITE;"Black"->Side.BLACK;else->if(Random.nextBoolean())Side.WHITE else Side.BLACK}}
    val match=remember {Match(seconds,human,if(human==Side.WHITE)player else opponent,if(human==Side.BLACK)player else opponent,if(human==Side.WHITE)elo else style?.botRating,if(human==Side.BLACK)elo else style?.botRating)}
    val audio=remember {BoardAudio(context.applicationContext)}
    DisposableEffect(audio){onDispose{audio.release()}}
    var clockTick by remember {mutableLongStateOf(android.os.SystemClock.elapsedRealtime())}
    var leave by remember {mutableStateOf(false)}
    var resign by remember {mutableStateOf(false)}
    val finished=match.finished
    var inferenceFailed by remember{mutableStateOf(false)}
    LaunchedEffect(finished){
        while(!match.finished){clockTick=android.os.SystemClock.elapsedRealtime();match.tick();delay(50)}
    }
    LaunchedEffect(match.revision,finished){
        if(!finished){
            val expected=match.revision
            if(!match.myTurn){
                if(match.executeBotPremove(expected))return@LaunchedEffect
                val start=android.os.SystemClock.elapsedRealtime()
                val target=match.botDelay(style)
                val history=match.engineHistory()
                val legal=match.legal.toList()
                val known=ReplicaOpponent.bookMove(history.last(),legal,expected,style)
                val policy=if(known==null&&engine!=null&&!inferenceFailed)try{
                    withContext(Dispatchers.Default){engine.policy(history,legal,style?.conditioningRating?:800,elo)}
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){inferenceFailed=true;null}
                else null
                val remaining=match.time(match.turn)
                val move=known?:withContext(Dispatchers.Default){
                    ReplicaOpponent.choose(history.last(),legal,expected,style,policy,evaluator,remaining,(target-(android.os.SystemClock.elapsedRealtime()-start)).coerceAtLeast(25))
                }
                delay((target-(android.os.SystemClock.elapsedRealtime()-start)).coerceAtLeast(0))
                match.applyBotMove(expected,move)
            }
            else if(match.queued.isNotEmpty()){delay(16);match.executePremove()}
            else { delay(80);match.prepareBotPremove(expected,style) }
        }
    }
    LaunchedEffect(match.last?.serial){if(sound)match.last?.let{audio.play(it.sound)}}
    LaunchedEffect(finished){if(finished)onFinished(match.pgn())}
    androidx.activity.compose.BackHandler {if(finished)onBack() else leave=true}
    fun copy(){(context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("CopyCat PGN",match.pgn()));Toast.makeText(context,"PGN copied",Toast.LENGTH_SHORT).show()}
    BoxWithConstraints(Modifier.fillMaxSize().background(dark).padding(horizontal=12.dp,vertical=8.dp)){
        val landscape=maxWidth>maxHeight
        val boardSize=if(landscape)minOf(maxWidth*.57f,maxHeight-12.dp) else minOf(maxWidth,(maxHeight-198.dp).coerceAtLeast(100.dp))
        val content:@Composable ()->Unit={
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={if(finished)onBack() else leave=true}){Icon(Icons.Rounded.ArrowBack,"Back")}
                Text(control,modifier=Modifier.weight(1f),fontWeight=FontWeight.Bold,color=green)
                Text(if(engine!=null&&!inferenceFailed&&evaluator!=null)"Hybrid replica" else if(engine!=null&&!inferenceFailed)"Maia + local tactics" else if(evaluator!=null)"Engine + style" else "Local tactics · limited",fontSize=12.sp,color=Color.Gray)
            }
            ClockRow("$opponent ("+(style?.botRating?.toString()?:"—")+")",opponentAvatar,match.time(opposite(human),clockTick),match.turn==opposite(human)&&!finished,avatarView)
            if(!landscape)BoardCanvas(match,Modifier.size(boardSize),pieceSet,boardTheme)
            ClockRow("$player ($elo)",avatar,match.time(human,clockTick),match.turn==human&&!finished,avatarView)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                if(finished)Text(match.reason+" · "+match.result,color=green,fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
                else Text(if(match.myTurn)"Your move" else "Opponent's move",color=Color.LightGray,modifier=Modifier.weight(1f))
                if(match.queued.isNotEmpty())TextButton(onClick={match.clear()}){Text("Clear ${match.queued.size}")}
                if(finished)Button(onClick={copy()}){Text("Copy PGN")}
                else TextButton(onClick={resign=true}){Text("Resign")}
            }
        }
        if(landscape)Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            BoardCanvas(match,Modifier.size(boardSize),pieceSet,boardTheme)
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)){content()}
        }else Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally){content()}
    }
    if(match.promotion!=null)AlertDialog(onDismissRequest={match.cancelPromotion()},title={Text("Promote pawn")},text={
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly){
            promotionPieces(human).forEach{p->TextButton(onClick={match.promote(p)}){Text(glyphs[p.kind()]?:"?",fontSize=32.sp)}}
        }
    },confirmButton={},dismissButton={TextButton(onClick={match.cancelPromotion()}){Text("Cancel")}})
    if(leave||resign)AlertDialog(onDismissRequest={leave=false;resign=false},title={Text(if(leave)"Leave game?" else "Resign?")},text={Text("The current game will end.")},
        confirmButton={TextButton(onClick={val exit=leave;leave=false;resign=false;match.resign();if(exit){onFinished(match.pgn());onBack()}}){Text(if(leave)"Leave" else "Resign")}},
        dismissButton={TextButton(onClick={leave=false;resign=false}){Text("Cancel")}})
}

@Composable private fun ClockRow(name:String,avatar:String,ms:Long,active:Boolean,avatarView:@Composable (String,String,Int)->Unit){
    val urgent=ms<10000
    val text=if(urgent)"%d:%02d.%d".format(ms/60000,ms/1000%60,ms/100%10) else "%d:%02d".format((ms+999)/60000,(ms+999)/1000%60)
    Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
        avatarView(name,avatar,36);Text(name,fontSize=16.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f),maxLines=1)
        Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if(active)green else panel).padding(horizontal=13.dp,vertical=8.dp)){
            Text(text,fontSize=25.sp,fontWeight=FontWeight.Black,color=if(urgent)Color(0xFFD83B3B) else if(active)dark else Color.White)
        }
    }
}

@Composable private fun BoardCanvas(match:Match,modifier:Modifier,pieceSet:String,boardTheme:String){
    val context=LocalContext.current
    var bitmaps by remember(pieceSet){mutableStateOf<Map<Piece,Bitmap>>(emptyMap())}
    LaunchedEffect(pieceSet){
        val loaded=withContext(Dispatchers.IO){
            Piece.values().filter{it!=Piece.NONE}.mapNotNull{p->
                val prefix=if(p.belongs(Side.WHITE))"w" else "b"
                val suffix=if(p.kind()=="KNIGHT")"N" else p.kind().take(1)
                val asset="pieces/"+pieceSet+"/"+prefix+suffix+".png"
                runCatching{context.assets.open(asset).use{BitmapFactory.decodeStream(it)}}.getOrNull()?.let{p to it}
            }.toMap()
        }
        bitmaps=loaded
    }
    val (lightSquare,darkSquare)=when(boardTheme){
        "Icy Sea"->Color(0xFFDDEAF2) to Color(0xFF7398AE)
        "Olive"->Color(0xFFEBEBCD) to Color(0xFF779556)
        else->pale to brown
    }
    val imagePaint=remember{Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)}
    val dest=remember{RectF()}

    var dimensions by remember {mutableStateOf(IntSize.Zero)}
    var dragged by remember {mutableStateOf<Square?>(null)}
    var dragPiece by remember {mutableStateOf(Piece.NONE)}
    var finger by remember {mutableStateOf(Offset.Zero)}
    var hover by remember {mutableStateOf<Square?>(null)}
    var marks by remember {mutableStateOf<Set<Square>>(emptySet())}
    var arrows by remember {mutableStateOf<Set<Pair<Square,Square>>>(emptySet())}
    var preview by remember {mutableStateOf<Pair<Square,Square>?>(null)}
    val animation=remember {Animatable(1f)}
    val checkAlpha=remember{Animatable(.25f)}
    LaunchedEffect(match.checkSquare){
        checkAlpha.snapTo(.25f)
        if(match.checkSquare!=null)while(true){checkAlpha.animateTo(.8f,tween(480,easing=FastOutSlowInEasing));checkAlpha.animateTo(.25f,tween(480,easing=FastOutSlowInEasing))}
    }
    val paint=remember {Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.create("serif",Typeface.NORMAL);textAlign=Paint.Align.CENTER}}
    val labelPaint=remember {Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)}}
    fun squareAt(p:Offset):Square? {
        val cell=dimensions.width/8f
        if(cell<=0||p.x<0||p.y<0||p.x>=dimensions.width||p.y>=dimensions.height)return null
        val c=(p.x/cell).toInt();val r=(p.y/cell).toInt()
        return if(match.human==Side.WHITE)square(c,7-r) else square(7-c,r)
    }
    LaunchedEffect(match.last?.serial){
        val move=match.last?:return@LaunchedEffect
        animation.snapTo(0f)
        val base=when(match.seconds){60->60;180->115;300->165;else->320}
        val first=move.moves.first()
        val distance=max(abs(file(first.to)-file(first.from)),abs(rank(first.to)-rank(first.from)))
        val duration=(base*(.75f+distance*.085f)).toInt().let{if(match.time(match.turn)<3000)minOf(it,70) else it}
        animation.animateTo(1f,tween(duration,easing=if(match.seconds==60)LinearEasing else FastOutSlowInEasing))
    }
    Canvas(modifier.clip(RoundedCornerShape(5.dp)).onSizeChanged{dimensions=it}.pointerInput(match){
        awaitEachGesture {
            val down=awaitFirstDown(requireUnconsumed=false)
            val start=squareAt(down.position)
            var moved=false
            var annotation=false
            var end=down.position
            var pen:androidx.compose.ui.input.pointer.PointerId?=null
            var penStart:Square?=null
            while(true){
                val event=awaitPointerEvent()
                val first=event.changes.firstOrNull{it.id==down.id}
                val second=event.changes.firstOrNull{it.id!=down.id&&it.pressed&&pen==null}
                if(first?.pressed==true&&second!=null){
                    annotation=true
                    dragged=null;dragPiece=Piece.NONE;hover=null
                    pen=second.id;penStart=squareAt(second.position)
                    preview=penStart?.let{it to it}
                    second.consume();first.consume()
                }
                if(annotation){
                    val change=event.changes.firstOrNull{it.id==pen}
                    if(change!=null){
                        val from=penStart;val to=squareAt(change.position)
                        preview=if(from!=null&&to!=null)from to to else null
                        change.consume()
                        if(!change.pressed){
                            if(from!=null&&to!=null){
                                if(from==to)marks=if(from in marks)marks-from else marks+from
                                else{val arrow=from to to;arrows=if(arrow in arrows)arrows-arrow else arrows+arrow}
                            }
                            pen=null;penStart=null;preview=null
                        }
                    }
                    first?.consume()
                    if(event.changes.none{it.pressed})break
                    continue
                }
                if(first==null)break
                end=first.position
                if(!first.pressed)break
                if(!moved && (end-down.position).getDistance()>viewConfiguration.touchSlop && start!=null && match.selectable(start)){
                    moved=true;match.choose(start);dragged=start;dragPiece=(if(match.myTurn)match.position else match.projected())[start]?:Piece.NONE
                }
                if(moved){finger=end;hover=squareAt(end);first.consume()}
            }
            if(!annotation&&start!=null){
                marks=emptySet();arrows=emptySet()
                if(moved){val target=squareAt(end);if(target!=null)match.request(start,target,true) else match.clear()}
                else match.tap(start)
            }
            dragged=null;dragPiece=Piece.NONE;hover=null;preview=null
        }
    }){
        val cell=size.width/8
        fun center(s:Square):Offset {
            val x=if(match.human==Side.WHITE)file(s) else 7-file(s)
            val y=if(match.human==Side.WHITE)7-rank(s) else rank(s)
            return Offset((x+.5f)*cell,(y+.5f)*cell)
        }
        fun top(s:Square)=center(s)-Offset(cell/2,cell/2)
        fun fill(s:Square,color:Color){drawRect(color,top(s),Size(cell,cell))}
        fun piece(p:Piece,at:Offset,scale:Float=1f,alpha:Int=255){
            if(p==Piece.NONE)return
            val bitmap=bitmaps[p]
            if(bitmap!=null){
                val half=cell*.49f*scale
                dest.set(at.x-half,at.y-half,at.x+half,at.y+half)
                imagePaint.alpha=alpha
                drawIntoCanvas{it.nativeCanvas.drawBitmap(bitmap,null,dest,imagePaint)}
                return
            }
            val ch=glyphs[p.kind()]?:"?"
            drawIntoCanvas {c->
                paint.textSize=cell*.87f*scale
                val baseline=at.y-(paint.ascent()+paint.descent())/2
                val white=p.belongs(Side.WHITE)
                paint.style=Paint.Style.STROKE;paint.strokeWidth=cell*.035f;paint.color=if(white)android.graphics.Color.rgb(39,33,26) else android.graphics.Color.rgb(232,217,190);paint.alpha=alpha
                c.nativeCanvas.drawText(ch,at.x,baseline,paint)
                paint.style=Paint.Style.FILL;paint.color=if(white)android.graphics.Color.rgb(255,250,233) else android.graphics.Color.rgb(29,28,26);paint.alpha=alpha
                c.nativeCanvas.drawText(ch,at.x,baseline,paint)
            }
        }
        for(s in squares)fill(s,if((file(s)+rank(s))%2==0)darkSquare else lightSquare)
        match.last?.moves?.firstOrNull()?.let{fill(it.from,Color(0x99D9D052));fill(it.to,Color(0x99D9D052))}
        match.queued.forEach{fill(it.from,Color(0x66FF5555));fill(it.to,Color(0x99FF5555))}
        match.selected?.let{fill(it,Color(0x996ABF38))}
        match.checkSquare?.let{fill(it,Color.Red.copy(alpha=checkAlpha.value))}
        marks.forEach{fill(it,Color(0x99D83B3B))}
        preview?.takeIf{it.first==it.second}?.let{fill(it.first,Color(0x66D83B3B))}
        hover?.let{fill(it,Color(0x55FFFFFF));drawRect(Color(0xAAFFFFFF),top(it),Size(cell,cell),style=Stroke(cell*.045f))}
        val targets=match.targets()
        val activeMotion=match.last?.moves.orEmpty().filterNot{match.last?.dragged==true&&it==match.last?.moves?.firstOrNull()}
        val progress=animation.value
        val displayed=if(match.queued.isNotEmpty()&&!match.myTurn)match.projected() else match.position
        for(s in squares){
            if(s==dragged||progress<1f&&activeMotion.any{it.to==s})continue
            val p=displayed[s]?:Piece.NONE
            piece(p,center(s),alpha=if(p!=match.position[s])180 else 255)
        }
        if(progress<1f)activeMotion.forEach{m->if(m.to!=dragged)piece(m.piece,center(m.from)+(center(m.to)-center(m.from))*progress)}
        targets.forEach{s->
            if(displayed[s]==Piece.NONE)drawCircle(Color(0x660C2310),cell*.13f,center(s))
            else drawCircle(Color(0x990C2310),cell*.43f,center(s),style=Stroke(cell*.065f))
        }
        drawIntoCanvas{c->
            labelPaint.textSize=cell*.19f
            for(i in 0..7){
                val s=if(match.human==Side.WHITE)square(i,0) else square(7-i,7)
                labelPaint.color=if((file(s)+rank(s))%2==0)android.graphics.Color.rgb(240,217,181) else android.graphics.Color.rgb(133,91,57)
                c.nativeCanvas.drawText(('a'+file(s)).toString(),(i+.78f)*cell,size.height-cell*.06f,labelPaint)
                val r=if(match.human==Side.WHITE)7-i else i
                val edge=if(match.human==Side.WHITE)square(0,r) else square(7,r)
                labelPaint.color=if((file(edge)+rank(edge))%2==0)android.graphics.Color.rgb(240,217,181) else android.graphics.Color.rgb(133,91,57)
                c.nativeCanvas.drawText((r+1).toString(),cell*.06f,(i+.21f)*cell,labelPaint)
            }
        }
        fun arrow(pair:Pair<Square,Square>,alpha:Float){
            if(pair.first==pair.second)return
            val a=center(pair.first);val b=center(pair.second)
            val delta=b-a;val length=delta.getDistance()
            if(length<=0f)return
            val unit=delta/length
            val normal=Offset(-unit.y,unit.x)
            val tip=b-unit*(cell*.12f)
            val neck=tip-unit*(cell*.28f)
            val color=Color(0xFFE34B45).copy(alpha=alpha)
            drawLine(color,a,neck,strokeWidth=cell*.15f,cap=androidx.compose.ui.graphics.StrokeCap.Round)
            val head=androidx.compose.ui.graphics.Path().apply{
                moveTo(tip.x,tip.y)
                val left=neck+normal*(cell*.21f);val right=neck-normal*(cell*.21f)
                lineTo(left.x,left.y);lineTo(right.x,right.y);close()
            }
            drawPath(head,color)
        }
        arrows.forEach{arrow(it,.78f)}
        preview?.let{arrow(it,.52f)}
        if(dragged!=null){drawCircle(Color.Black.copy(alpha=.28f),cell*.44f,finger+Offset(0f,cell*.18f));piece(dragPiece,finger-Offset(0f,cell*.1f),1.2f)}
    }
}
