package app.qingjian.inputmethod.keyboard

import android.graphics.*
import android.view.animation.AnimationUtils
import kotlin.math.*
import kotlin.random.Random

/** Style 8/9/10 showcase animation layer: ripple, sparks, circuit pulses and press rebound. */
internal class ThemeShowcaseFx(private val density: Float) {
    private class Ripple { var x=0f; var y=0f; var at=-10_000L }
    private class Spark { var x=0f; var y=0f; var vx=0f; var vy=0f; var size=0f; var at=-10_000L }
    private class Pulse { var fromCx=0f; var fromCy=0f; var toCx=0f; var toCy=0f; var at=-10_000L }
    private class KeyAnim { var fingers=0; var hitAt=-10_000L; var upAt=-10_000L }
    private val ripples=Array(10){Ripple()}
    private val sparks=Array(120){Spark()}
    private val pulses=Array(40){Pulse()}
    private val keyAnim=HashMap<Int,KeyAnim>()
    private var nextRipple=0; private var nextSpark=0; private var nextPulse=0
    private val fill=Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave=Paint(Paint.ANTI_ALIAS_FLAG)
    private val sprite=Paint(Paint.FILTER_BITMAP_FLAG)
    private val tmp=RectF()
    private val glow=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).also { bitmap ->
        val p=Paint().apply { shader=RadialGradient(32f,32f,32f,
            intArrayOf(Color.WHITE,0x8899CCFF.toInt(),Color.TRANSPARENT),floatArrayOf(0f,.25f,1f),Shader.TileMode.CLAMP) }
        Canvas(bitmap).drawCircle(32f,32f,32f,p)
    }
    private val stars=FloatArray(120){Random.nextFloat()}
    private var keyboardW=1f; private var keyboardH=1f

    fun onSizeChanged(w:Int,h:Int) {
        keyboardW=w.toFloat().coerceAtLeast(1f); keyboardH=h.toFloat().coerceAtLeast(1f)
        wave.shader=RadialGradient(0f,0f,1f,intArrayOf(0,0,0x99FFFFFF.toInt(),0),
            floatArrayOf(0f,.6f,.86f,1f),Shader.TileMode.CLAMP)
    }
    fun clear() {
        keyAnim.clear(); ripples.forEach{it.at=-10_000L}; sparks.forEach{it.at=-10_000L}; pulses.forEach{it.at=-10_000L}
    }
    fun onKeyDown(style:Int,keyIndex:Int,x:Float,y:Float,keyBounds:RectF,allKeys:List<RectF>) {
        if(style !in 8..10) return
        val now=clock(); val anim=keyAnim.getOrPut(keyIndex){KeyAnim()}
        anim.fingers++; anim.hitAt=now
        when(style) {
            8 -> { val r=ripples[nextRipple++%ripples.size]; r.x=x; r.y=y; r.at=now }
            9 -> repeat(8) {
                val s=sparks[nextSpark++%sparks.size]; s.x=x; s.y=y
                s.vx=(Random.nextFloat()-.5f)*180f*density
                s.vy=-(60f+Random.nextFloat()*180f)*density
                s.size=(4f+Random.nextFloat()*7f)*density; s.at=now
            }
            10 -> {
                val threshold=keyboardW/10f*1.7f; val cx=keyBounds.centerX(); val cy=keyBounds.centerY()
                allKeys.forEachIndexed { i,rect ->
                    if(i==keyIndex) return@forEachIndexed
                    if(hypot(rect.centerX()-cx,rect.centerY()-cy)<threshold) {
                        val p=pulses[nextPulse++%pulses.size]
                        p.fromCx=cx; p.fromCy=cy; p.toCx=rect.centerX(); p.toCy=rect.centerY(); p.at=now
                    }
                }
            }
        }
    }
    fun onKeyUp(style:Int,keyIndex:Int) {
        if(style !in 8..10) return
        val a=keyAnim[keyIndex]?:return
        a.fingers=(a.fingers-1).coerceAtLeast(0); a.upAt=clock()
    }
    fun keyScale(style:Int,keyIndex:Int):Float {
        if(style !in 8..10) return 1f
        val a=keyAnim[keyIndex]?:return 1f
        if(a.fingers>0) return .91f
        val t=(clock()-a.upAt)/1000f
        return if(t in 0f..0.35f) 1f-.09f*exp(-12.0*t).toFloat()*cos(24.0*t).toFloat() else 1f
    }
    fun keyEnergy(style:Int,keyIndex:Int,keyBounds:RectF):Float {
        if(style !in 8..10) return 0f
        val now=clock(); val a=keyAnim[keyIndex]; var e=0f
        if(a!=null) { val age=now-a.hitAt; if(age in 0 until 260)e=(1f-age/260f).pow(2); if(a.fingers>0)e=max(e,.6f) }
        if(style==8) for(r in ripples) {
            val t=(now-r.at)/600f; if(t !in 0f..1f)continue
            val d=hypot(keyBounds.centerX()-r.x,keyBounds.centerY()-r.y)
            val off=(d-radius(t)*.86f)/(28f*density); e=max(e,exp(-off*off)*(1f-t)*.55f)
        }
        if(style==10) for(p in pulses) {
            val t=(now-p.at-130)/220f
            if(t in 0f..1f && hypot(keyBounds.centerX()-p.toCx,keyBounds.centerY()-p.toCy)<8f*density)
                e=max(e,sin(t*PI.toFloat())*.55f)
        }
        return e.coerceIn(0f,1f)
    }
    fun drawOverlay(canvas:Canvas,style:Int):Boolean {
        if(style !in 8..10)return false
        val now=clock(); var running=false
        if(style==9) {
            for(i in 0 until stars.size-2 step 3) {
                fill.color=Color.WHITE
                fill.alpha=(35+stars[i+2]*100+sin(now*0.003f+stars[i]*PI.toFloat())*45f).toInt().coerceIn(18,180)
                canvas.drawCircle(stars[i]*keyboardW,stars[i+1]*keyboardH,stars[i+2]*1.5f*density,fill)
            }; running=true
        }
        when(style) {
            8 -> for(r in ripples) {
                val t=(now-r.at)/600f;if(t>=1f)continue;running=true
                wave.alpha=(255*(1-t).pow(2)).toInt();canvas.save();canvas.translate(r.x,r.y)
                canvas.scale(radius(t),radius(t));canvas.drawCircle(0f,0f,1f,wave);canvas.restore()
            }
            9 -> for(s in sparks) {
                val sec=(now-s.at)/1000f;if(sec>=.7f)continue;running=true
                val drag=(1-exp(-3*sec))/3;val x=s.x+s.vx*drag;val y=s.y+s.vy*drag
                val r=s.size*(1-sec/.9f);sprite.alpha=(255*(1-sec/.7f)).toInt()
                tmp.set(x-r,y-r,x+r,y+r);canvas.drawBitmap(glow,null,tmp,sprite)
            }
            10 -> for(p in pulses) {
                val t=(now-p.at)/240f;if(t>=1f)continue;running=true
                val hx=abs(p.toCx-p.fromCx);val vy=abs(p.toCy-p.fromCy)
                for(tail in 0 until 7) {
                    val u=t-tail*.045f;if(u<0f)break
                    val d=u*(hx+vy);val x=p.fromCx+sign(p.toCx-p.fromCx)*min(d,hx)
                    val y=p.fromCy+sign(p.toCy-p.fromCy)*max(0f,d-hx);val r=(8-tail)*density
                    sprite.alpha=(230*(1-t)*(1-tail/7f)).toInt();tmp.set(x-r,y-r,x+r,y+r)
                    canvas.drawBitmap(glow,null,tmp,sprite)
                }
            }
        }
        for(a in keyAnim.values) if(a.fingers>0 || now-a.hitAt<260 || now-a.upAt<350) {running=true;break}
        return running
    }
    private fun radius(t:Float)=12f*density+(1f-(1f-t).pow(3))*170f*density
    private fun clock()=AnimationUtils.currentAnimationTimeMillis()
}
