package app.qingjian.inputmethod.candidates
import java.security.SecureRandom
data class RandomPasswordConfig(var length:Int=12,var useDigits:Boolean=true,var useLetters:Boolean=true,var useSymbols:Boolean=true,var letterCase:Int=2,var preciseCounts:Boolean=false,var digitCount:Int=4,var letterCount:Int=6,var symbolCount:Int=2){
/** 精确数量步进：调整目标类型时从其它启用类型借出/归还字符名额，不做比例缩放。 */
fun adjustCount(which: Int, delta: Int) {
    if (!preciseCounts || delta == 0) return
    length = length.coerceIn(4, 20)
    fun enabled(i: Int) = when (i) {
        0 -> useDigits
        1 -> useLetters
        else -> useSymbols
    }
    fun get(i: Int) = when (i) {
        0 -> if (useDigits) digitCount.coerceAtLeast(0) else 0
        1 -> if (useLetters) letterCount.coerceAtLeast(0) else 0
        else -> if (useSymbols) symbolCount.coerceAtLeast(0) else 0
    }
    fun set(i: Int, value: Int) {
        when (i) {
            0 -> { if (useDigits) digitCount = value.coerceAtLeast(0) }
            1 -> { if (useLetters) letterCount = value.coerceAtLeast(0) }
            else -> { if (useSymbols) symbolCount = value.coerceAtLeast(0) }
        }
    }
    if (!enabled(which)) return
    val current = get(which)
    val next = (current + delta).coerceIn(0, length)
    var need = next - current
    if (need == 0) return
    set(which, next)
    val others = listOf(0, 1, 2).filter { it != which && enabled(it) }
    if (need > 0) {
        // 目标类型增加：从其它启用类扣减；不足时把目标值回退到可借到的数量。
        for (i in others) {
            while (need > 0 && get(i) > 0) {
                set(i, get(i) - 1)
                need--
            }
        }
        if (need > 0) set(which, get(which) - need)
    } else {
        // 目标类型减少：释放的名额优先给其它启用类，保持总数等于 length。
        var give = -need
        for (i in others) {
            if (give <= 0) break
            set(i, get(i) + give)
            give = 0
        }
    }
    // 防止异常状态下数量总和漂移；正常步进不会触发比例缩放。
    val sum = get(0) + get(1) + get(2)
    if (sum != length && others.isNotEmpty()) {
        set(others.first(), (get(others.first()) + length - sum).coerceAtLeast(0))
    }
}
fun clamp(){length=length.coerceIn(4,20);if(!useDigits&&!useLetters&&!useSymbols)useDigits=true;if(!preciseCounts)return
val n=listOf(useDigits,useLetters,useSymbols).count{it};var d=if(useDigits)digitCount.coerceAtLeast(0)else 0;var l=if(useLetters)letterCount.coerceAtLeast(0)else 0;var s=if(useSymbols)symbolCount.coerceAtLeast(0)else 0;val sum=d+l+s
if(sum==0){val b=length/n.coerceAtLeast(1);var r=length-b*n;if(useDigits)d=b+if(r-->0)1 else 0;if(useLetters)l=b+if(r-->0)1 else 0;if(useSymbols)s=b+if(r>0)1 else 0}else if(sum!=length){val f=length.toFloat()/sum;d=if(useDigits)(d*f).toInt()else 0;l=if(useLetters)(l*f).toInt()else 0;s=if(useSymbols)(s*f).toInt()else 0;var left=length-d-l-s;while(left>0){when{useDigits->{d++;left--};useLetters->{l++;left--};useSymbols->{s++;left--};else->break}};while(left<0){when{useDigits&&d>0->{d--;left++};useLetters&&l>0->{l--;left++};useSymbols&&s>0->{s--;left++};else->break}}};digitCount=d;letterCount=l;symbolCount=s}}
object RandomPasswordGenerator{private val rng=SecureRandom();private const val DIGITS="0123456789";private const val LOWER="abcdefghijkmnopqrstuvwxyz";private const val UPPER="ABCDEFGHJKLMNPQRSTUVWXYZ";private const val SYMBOLS="!@#$%^&*_-+=?"
fun generate(config:RandomPasswordConfig):String{config.clamp();val letters=when(config.letterCase){0->LOWER;1->UPPER;else->LOWER+UPPER};val pool=buildString{if(config.useDigits)append(DIGITS);if(config.useLetters)append(letters);if(config.useSymbols)append(SYMBOLS)};if(pool.isEmpty())return DIGITS.take(config.length);val out=CharArray(config.length);var i=0
if(config.preciseCounts){repeat(config.digitCount){out[i++]=DIGITS[rng.nextInt(DIGITS.length)]};repeat(config.letterCount){out[i++]=letters[rng.nextInt(letters.length)]};repeat(config.symbolCount){out[i++]=SYMBOLS[rng.nextInt(SYMBOLS.length)]}}else{if(config.useDigits&&i<out.size)out[i++]=DIGITS[rng.nextInt(DIGITS.length)];if(config.useLetters&&i<out.size)out[i++]=letters[rng.nextInt(letters.length)];if(config.useSymbols&&i<out.size)out[i++]=SYMBOLS[rng.nextInt(SYMBOLS.length)]}
while(i<out.size)out[i++]=pool[rng.nextInt(pool.length)];for(k in out.lastIndex downTo 1){val j=rng.nextInt(k+1);val t=out[k];out[k]=out[j];out[j]=t};return String(out)}}
