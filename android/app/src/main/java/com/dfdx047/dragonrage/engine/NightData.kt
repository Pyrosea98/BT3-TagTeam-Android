package com.dfdx047.dragonrage.engine

import android.content.res.AssetManager
import android.system.Os
import android.util.AtomicFile
import com.dfdx047.dragonrage.data.GamePaths
import java.io.*
import java.security.MessageDigest

internal object NightData {
    private const val revision = "c4c89c99fbc6873fabb76f3cc3396a1e372bcf525de2221ea5ddc63c0a82bb52"
    private const val index = "ny31/data.tsv"
    private const val count = 73702
    private val hex = "0123456789abcdef"
    private val paths = Regex("(assets/(dramatic|terrain|mega)|gamedata/(beta8|mods|p25_1|p25_2|dlc))/[a-zA-Z0-9._/ +\\-]+")
    private val donor = Regex("gamedata/(pzs3us[12]|pak3us[34])/[0-9]{5}[.]bin")
    private val mapBases = HashMap<String,String>()
    private fun fingerprint(d: MessageDigest): String = buildString(64) {
        for (v in d.digest()) { val i=v.toInt() and 255; append(hex[i shr 4]); append(hex[i and 15]) }
    }
    private class Mask(private val mask: InputStream,private val original: InputStream): InputStream() {
        val block = ByteArray(65536)
        val single = ByteArray(1)
        override fun read(): Int = if (read(single,0,1)<0) -1 else single[0].toInt() and 255
        override fun read(b:ByteArray,off:Int,len:Int):Int {
            if(len==0)return 0
            val n=mask.read(b,off,minOf(len,block.size))
            if(n<0){ check(original.read()<0);return -1 }
            var pos=0
            while(pos<n){val r=original.read(block,pos,n-pos);check(r>0);pos+=r}
            for(i in 0 until n)b[off+i]=(b[off+i].toInt() xor block[i].toInt()).toByte()
            return n
        }
        override fun close(){try{mask.close()}finally{original.close()}}
    }
    fun asset(a:AssetManager,name:String):InputStream {
        val parent=synchronized(mapBases){
            if(mapBases.isEmpty())a.open("ny31/maps.tsv").bufferedReader().useLines { lines ->
                lines.forEach { val (x,y)=it.split('\t');mapBases[x]=y }
            }
            mapBases[name]
        }
        return if(parent==null)a.open(name) else Mask(a.open(name),a.open(parent))
    }
    private fun stamp(g:GamePaths)=File(g.gameData,".night-data")
    fun needed(g:GamePaths):Boolean = !stamp(g).isFile || stamp(g).readText()!=revision
    // The app cannot enter the engine before the marker is written. Every destination
    // is independently resumable after interruption; never overwrite an unknown file.
    @Synchronized fun install(a:AssetManager,g:GamePaths,closing:()->Boolean) {
        if(!needed(g))return
        val root=g.root.canonicalFile
        check(g.installedMarker.isFile && g.gameData.canonicalFile==File(root,"gamedata"))
        val buf=ByteArray(131072)
        fun digest(stream: InputStream):String = stream.use {
            val d=MessageDigest.getInstance("SHA-256")
            while(true){check(!closing());val n=it.read(buf);if(n<0)break;d.update(buf,0,n)}
            fingerprint(d)
        }
        check(digest(a.open(index))==revision)
        fun owned(path:String):File{
            check(paths.matches(path)&&!path.contains("..")&&!path.contains("//"))
            return File(root,path).also { check(it.canonicalFile==it) }
        }
        fun rows(run:(List<String>)->Unit) {
            var n=0
            a.open(index).bufferedReader().useLines { lines -> lines.forEach { line ->
                check(!closing())
                val row=line.split('\t')
                check(row.size==7)
                run(row);n++
            } }
            check(n==count)
        }
        var needed=0L
        val complete=java.util.BitSet(count)
        var rowId=0
        rows { r ->
            val f=owned(r[1])
            if(f.exists()){
                check(f.isFile)
                val before=digest(f.inputStream())
                if(before==r[2])complete.set(rowId) else check(before==r[4]){"Unrecognized local data: "+r[1]}
            }
            if(!complete[rowId])needed+=r[3].toLong()+4096L
            rowId++
        }
        check(root.usableSpace>=needed+256L*1024*1024){"Not enough free space for the game update"}
        ImportedBank(root).use { bank ->
        rowId=0
        rows { r ->
            if(complete[rowId++])return@rows
            val f=owned(r[1]);val dir=f.parentFile!!
            check(dir.isDirectory || dir.mkdirs())
            val temp=File(dir,f.name+".ny31.tmp")
            check(temp.canonicalFile==temp && (!temp.exists() || temp.isFile))
            val stream=when(r[0]){
                "D","X" -> {
                    check(donor.matches(r[5]))
                    val stream=bank.open(r[5],r[3].toLong())
                    if(r[0]=="D")stream else try { Mask(a.open("ny31/"+r[2]),stream) }
                    catch (e:Throwable) { stream.close();throw e }
                }
                "R" -> owned(r[5]).inputStream()
                "A" -> a.open("ny31/"+r[2])
                else -> error("bad data plan")
            }
            stream.use { input ->
                val d=MessageDigest.getInstance("SHA-256")
                var total=0L
                val length=r[3].toLong()
                temp.outputStream().use { output ->
                    while(true){
                        check(!closing())
                        val n=input.read(buf)
                        if(n<0)break
                        total+=n;check(total<=length)
                        output.write(buf,0,n);d.update(buf,0,n)
                    }
                }
                check(total==length && fingerprint(d)==r[2]){"Game update failed verification: "+r[1]}
                if(f.exists())check(r[4]!="-" && digest(f.inputStream())==r[4])
                Os.rename(temp.path,f.path)
            }
        }
        }
        val marker=AtomicFile(stamp(g));val handle=marker.startWrite()
        try{handle.write(revision.toByteArray());marker.finishWrite(handle)}
        catch(e:Exception){marker.failWrite(handle);throw e}
    }
}
