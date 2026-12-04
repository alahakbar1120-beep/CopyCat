package com.copycat.chess

import android.content.Context
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.HttpURLConnection

private class HttpStatus(val code:Int):IOException("Chess.com HTTP $code")
internal class ChessArchive {
    private fun json(url:String):JSONObject{
        require(url.startsWith("https://api.chess.com/pub/player/"))
        val conn=URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout=15000;conn.readTimeout=30000
        conn.setRequestProperty("User-Agent","CopyCat Android chess archive importer/0.3")
        try{
            if(conn.responseCode!=200)throw HttpStatus(conn.responseCode)
            return JSONObject(conn.inputStream.bufferedReader().use{it.readText()})
        }finally{conn.disconnect()}
    }
    suspend fun download(name:String,count:Int,progress:suspend(Int,String)->Unit):Pair<List<ArchiveGame>,String>{
        require(name.matches(Regex("[A-Za-z0-9_-]{1,32}")))
        val base="https://api.chess.com/pub/player/"+profileKey(name)
        val avatar=json(base).optString("avatar")
        val archives=json("$base/games/archives").getJSONArray("archives")
        val months=(0 until archives.length()).map{archives.getString(it)}.sortedDescending()
        val found=linkedMapOf<String,ArchiveGame>()
        for((index,url) in months.withIndex()){
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if(!url.matches(Regex(Regex.escape(base)+"/games/\\d{4}/\\d{2}")))continue
            progress(found.size,"Downloading archive "+(index+1)+"/"+months.size)
            val games=json(url).getJSONArray("games")
            for(i in 0 until games.length()){
                val g=games.getJSONObject(i)
                val tc=controlSeconds(g.optString("time_control"))?:continue
                if(g.optString("rules")!="chess")continue
                val w=g.optJSONObject("white")?:continue;val b=g.optJSONObject("black")?:continue
                val white=w.optString("username").equals(name,true)
                if(!white&&!b.optString("username").equals(name,true))continue
                val pgn=g.optString("pgn")
                if(pgn.isBlank()||pgn.contains("[SetUp \"1\"]")||pgn.contains("[FEN "))continue
                val id=g.optString("uuid").ifBlank{g.optString("url")}
                if(id.isBlank())continue
                val own=if(white)w else b
                val result=when(own.optString("result")){
                    "win"->1.0
                    "agreed","repetition","stalemate","insufficient","50move","timevsinsufficient"->.5
                    "checkmated","timeout","resigned","abandoned","lose"->0.0
                    else->null
                }
                found[id]=ArchiveGame(id,pgn,tc,g.optLong("end_time"),white,own.optInt("rating"),(if(white)b else w).optInt("rating"),result,g.optBoolean("rated",false))
            }
            if(found.size>=count)break
        }
        return found.values.sortedByDescending{it.end}.take(count) to avatar
    }
}
internal class ReplicaWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params){
    private fun foreground():ForegroundInfo{
        val manager=applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel="copycat_analysis"
        manager.createNotificationChannel(NotificationChannel(channel,"Replica analysis",NotificationManager.IMPORTANCE_LOW))
        val notification=Notification.Builder(applicationContext,channel)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("CopyCat · Analyzing games")
            .setContentText("Building a local replica profile")
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null,"Cancel",WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)).build())
            .build()
        return ForegroundInfo(id.hashCode() and Int.MAX_VALUE,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
    private fun cacheAvatar(name:String,remote:String):String{
        if(remote.isBlank())return ""
        return runCatching{
            val url=URL(remote)
            val host=url.host.lowercase()
            require(url.protocol=="https"&&(host=="chess.com"||host.endsWith(".chess.com")||host=="chesscomfiles.com"||host.endsWith(".chesscomfiles.com")))
            val connection=url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects=false
            connection.connectTimeout=5000;connection.readTimeout=5000
            val bytes=try{
                require(connection.responseCode==200)
                connection.inputStream.use{input->
                    val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                    while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=2_000_000);out.write(buffer,0,n)}
                    out.toByteArray()
                }
            }finally{connection.disconnect()}
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            require(bounds.outWidth in 1..4096&&bounds.outHeight in 1..4096)
            var sample=1
            while(maxOf(bounds.outWidth,bounds.outHeight)/sample>256)sample*=2
            val bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})?:error("Invalid avatar")
            val file=File(applicationContext.filesDir,"avatar_"+profileKey(name)+".png")
            try{file.outputStream().use{bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}}finally{bitmap.recycle()}
            Uri.fromFile(file).toString()
        }.getOrDefault("")
    }
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val name=inputData.getString("name")?:return@withContext Result.failure()
        val count=inputData.getInt("count",100).coerceIn(20,500)
        val deep=inputData.getBoolean("deep",false)
        try{
            try{setForeground(foreground())}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){/* OS may disallow foreground work; ordinary worker is the fallback. */}
            val start=System.currentTimeMillis()
            val (games,avatar)=ChessArchive().download(name,count){n,msg->setProgress(workDataOf("stage" to msg,"done" to n,"total" to count))}
            if(games.isEmpty())return@withContext Result.failure(workDataOf("error" to "No matching standard chess games"))
            val buckets=supportedControls.associateWith{StyleBucket(it)}
            val newestByControl=games.groupBy{it.seconds}.mapValues{(_,g)->g.maxOf{it.end}}
            // Newest games per control are held out, not used to fit the validation profile.
            val held=games.groupBy{it.seconds}.values.flatMap{g->if(g.size>=10)g.take((g.size/5).coerceAtMost(if(deep)16 else 8)) else emptyList()}
            val holdIds=held.map{it.id}.toSet()
            val training=games.filterNot{it.id in holdIds}
            for((i,g) in training.withIndex()){
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                buckets.getValue(g.seconds).observe(g,newestByControl.getValue(g.seconds))
                if(i%5==0||i==training.lastIndex)setProgress(workDataOf("stage" to "Analyzing moves","done" to i+1,"total" to training.size))
            }
            if(buckets.values.sumOf{it.games}==0)return@withContext Result.failure(workDataOf("error" to "No valid PGN could be parsed"))
            mergeOpeningEvidence(buckets.values)
            setProgress(workDataOf("stage" to "Preparing Maia model","done" to 0,"total" to 1))
            var maiaError=""
            val modelReady=try{
                MaiaEngine.download(applicationContext)
                MaiaEngine.open(applicationContext).use{engine->
                    for((i,g) in held.withIndex()){
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        buckets.getValue(g.seconds).validate(g,engine)
                        setProgress(workDataOf("stage" to "Validating similarity","done" to i+1,"total" to held.size))
                    }
                }
                true
            }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){maiaError=(e.message?:"Maia initialization failed").take(180);false}
            // Only sample recent games; full-depth evaluation of all positions is too slow.
            val sfReady=try{
                Stockfish.open(applicationContext).use{sf->
                    val sample=games.groupBy{it.seconds}.values.flatMap{it.take(if(deep)100 else 30)}
                    for((i,g) in sample.withIndex()){
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        buckets.getValue(g.seconds).observeLosses(g,sf,if(deep)1200 else 420,deep)
                        setProgress(workDataOf("stage" to "Measuring errors","done" to i+1,"total" to sample.size))
                    }
                }
                true
            }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){false}
            // Rebuild newest-first after held-out evaluation.
            val finalBuckets=supportedControls.associateWith{StyleBucket(it)}
            for((i,g) in games.withIndex()){
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                finalBuckets.getValue(g.seconds).observe(g,newestByControl.getValue(g.seconds))
                if(i%10==0||i==games.lastIndex)setProgress(workDataOf("stage" to "Fitting final profile","done" to i+1,"total" to games.size))
            }
            for((control,b) in finalBuckets){
                val trained=buckets.getValue(control)
                b.tested=trained.tested;b.hits=trained.hits;b.baselineHits=trained.baselineHits
                b.losses.putAll(trained.losses)
                b.contextualLosses.putAll(trained.contextualLosses)
            }
            mergeOpeningEvidence(finalBuckets.values)
            val style=ReplicaStyle(name,finalBuckets,cacheAvatar(name,avatar),schema=4,deep=deep)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            ReplicaStyle.save(applicationContext,style)
            Result.success(workDataOf("count" to style.count,"elapsed" to System.currentTimeMillis()-start,"maia" to modelReady,"stockfish" to sfReady,"maiaError" to maiaError,"deep" to deep))
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:HttpStatus){if((e.code==429||e.code>=500)&&runAttemptCount<3)Result.retry() else Result.failure(workDataOf("error" to (e.message?:"HTTP error")))}
        catch(e:IOException){if(runAttemptCount<3)Result.retry() else Result.failure(workDataOf("error" to (e.message?:"Network error")))}
        catch(e:Exception){Result.failure(workDataOf("error" to (e.message?:"Analysis error")))}
    }
    companion object{
        fun workName(name:String)="replica-"+profileKey(name)
        fun enqueue(context:Context,name:String,count:Int,deep:Boolean=false){
            val request=OneTimeWorkRequestBuilder<ReplicaWorker>().setInputData(workDataOf("name" to name,"count" to count,"deep" to deep))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,java.util.concurrent.TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork(workName(name),ExistingWorkPolicy.KEEP,request)
        }
        fun cancel(context:Context,name:String){WorkManager.getInstance(context).cancelUniqueWork(workName(name))}
    }
}
