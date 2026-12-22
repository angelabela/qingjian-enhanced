package app.qingjian.inputmethod.panel.clipboard

import kotlin.math.max

enum class ClipKind(val label: String) {
    PHONE("电话"), URL("网址"), IP("IP地址"), EMAIL("邮箱"), ADDRESS("地址"), CODE("代码"),
    VERIFY("验证码"), ID_CARD("身份证"), BANK_CARD("银行卡"), EXPRESS("快递单号"), PLATE("车牌"), TEXT("文本")
}
data class ClipInfo(val kind: ClipKind, val score: Float, val reason: String, val contains: Set<ClipKind> = emptySet())

/** 本地严格分类：主分类要求整条匹配，正文中出现的类型只作为辅助标签，不参与严格筛选。 */
object ClipClassifier {
    const val VERSION = 2
    var minScore = 0.7f
    var pureDigitsAsVerify = true

    private val phone = Regex("""(?:(?:\+?86|0086)[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}|0\d{2,3}[ -]?\d{7,8}(?:[ -]?\d{1,6})?|[48]00[ -]?\d{3}[ -]?\d{4}""")
    private val phoneInside = Regex("""(?<!\d)(?:(?:\+?86|0086)[ -]?)?1[3-9]\d[ -]?\d{4}[ -]?\d{4}(?!\d)""")
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,24}""")
    private val url = Regex("""(?i)(?:https?://|www\.)[^\s<>]+""")
    private val ip = Regex("""(?<![\d.])(?:\d{1,3}\.){3}\d{1,3}(?![\d.])""")
    private val idCard = Regex("""[1-9]\d{5}(?:18|19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[\dXx]""")
    private val codeWord = Regex("""验证码|校验码|动态码|确认码|取件码|提取码|code""", RegexOption.IGNORE_CASE)
    private val codeNumber = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val express = Regex("""SF\d{12,15}|JD[A-Z]{0,2}\d{10,15}|YT\d{13}|[A-Z]{2}\d{9}[A-Z]{2}""")
    private val plate = Regex("""[京津沪渝冀豫云辽黑湘皖鲁新苏浙赣鄂桂甘晋蒙陕吉闽贵粤青藏川宁琼使领][A-HJ-NP-Z][A-HJ-NP-Z0-9]{4,5}[A-HJ-NP-Z0-9挂学警港澳]""")
    private val urlTlds = setOf("com","cn","net","org","io","co","dev","app","edu","gov","info","top","xyz","me","tv","cc","vip","site","online","tech","cloud","ai","shop","store","club","fun","link","pro","biz","mobi","asia","hk","tw","jp","kr","us","uk","de","fr","ru","in")

    private fun normalize(raw: String) = raw.trim().replace('０','0').replace('１','1').replace('２','2').replace('３','3').replace('４','4').replace('５','5').replace('６','6').replace('７','7').replace('８','8').replace('９','9')
        .replace('Ａ','A').replace('Ｂ','B').replace('Ｃ','C').replace('Ｄ','D').replace('Ｅ','E').replace('Ｆ','F').replace('Ｇ','G').replace('Ｈ','H').replace('Ｉ','I').replace('Ｊ','J').replace('Ｋ','K').replace('Ｌ','L').replace('Ｍ','M').replace('Ｎ','N').replace('Ｏ','O').replace('Ｐ','P').replace('Ｑ','Q').replace('Ｒ','R').replace('Ｓ','S').replace('Ｔ','T').replace('Ｕ','U').replace('Ｖ','V').replace('Ｗ','W').replace('Ｘ','X').replace('Ｙ','Y').replace('Ｚ','Z')
        .replace('ａ','a').replace('ｂ','b').replace('ｃ','c').replace('ｄ','d').replace('ｅ','e').replace('ｆ','f').replace('ｇ','g').replace('ｈ','h').replace('ｉ','i').replace('ｊ','j').replace('ｋ','k').replace('ｌ','l').replace('ｍ','m').replace('ｎ','n').replace('ｏ','o').replace('ｐ','p').replace('ｑ','q').replace('ｒ','r').replace('ｓ','s').replace('ｔ','t').replace('ｕ','u').replace('ｖ','v').replace('ｗ','w').replace('ｘ','x').replace('ｙ','y').replace('ｚ','z')
        .replace('＋','+').replace('－','-').replace('—','-').replace('–','-').replace('\u00A0',' ').replace('\u3000',' ').replace("\u200B","").replace("\u200C","").replace("\u200D","").replace("\uFEFF","")

    private fun validIp(s: String): Boolean {
        val p=s.split('.'); return p.size==4 && p.all { it.length in 1..3 && it.all(Char::isDigit) && (it.length==1 || it[0]!='0') && it.toInt()<=255 }
    }
    private fun luhn(s: String): Boolean {
        var sum=0; var alt=false
        for(i in s.length-1 downTo 0) { var n=s[i]-'0'; if(alt){n*=2;if(n>9)n-=9};sum+=n;alt=!alt }
        return sum%10==0
    }
    private fun idOk(s:String):Boolean {
        val w=intArrayOf(7,9,10,5,8,4,2,1,6,3,7,9,10,5,8,4,2); var sum=0
        for(i in 0..16) sum+=(s[i]-'0')*w[i]
        return "10X98765432"[sum%11]==s[17].uppercaseChar()
    }
    private fun urlWhole(t:String):Boolean {
        if(t.any(Char::isWhitespace)) return false
        if(Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s/?#]+(?:[/?#]\S*)?""").matches(t)) return true
        val host=t.substringBeforeAny('/', '?','#')
        val labels=host.substringBefore(':').split('.')
        return labels.size>=2 && labels.all { it.isNotEmpty() && !it.startsWith("-") && !it.endsWith("-") } &&
            (host.startsWith("www.",true) || labels.last().lowercase() in urlTlds) && labels.last().any { it.isLetter() }
    }
    private fun String.substringBeforeAny(vararg chars:Char):String { val i=indexOfAny(chars);return if(i<0)this else substring(0,i) }
    private fun addressScore(t:String):Float {
        if(t.length !in 6..100 || t.any { it in "。！？!?;；" }) return 0f
        val road=Regex("路|街|大道|巷|弄|胡同|村|镇|乡|大厦|广场|小区|花园").containsMatchIn(t)
        val num=Regex("""\d+(?:-\d+)?\s*(?:号|栋|幢|座|单元|室|楼|层|户)|[一二三四五六七八九十百]+号""").containsMatchIn(t)
        val prov=Regex("省|自治区|特别行政区|市").containsMatchIn(t)
        val dist=Regex("区|县|旗|盟|州").containsMatchIn(t)
        return when { prov&&dist&&road&&num -> .95f; road&&num || prov&&dist&&(road||num) -> .85f; else -> 0f }
    }
    private fun codeScore(t:String):Float {
        if(t.length<4) return 0f
        if((t.startsWith("{")&&t.endsWith("}")||t.startsWith("[")&&t.endsWith("]"))&&t.contains(":")&&t.contains('"')) return .95f
        val lines=t.lines().filter(String::isNotBlank)
        val kw=Regex("""^\s*(import |package |#include|public |private |class |interface |enum |fun |def |fn |let |const |var |val |return\b|if\s*\(|for\s*\(|//|/\*)""")
        val sym=Regex("""(?:[;{}]\s*$|=>|->|::|==|!=|&&|\|\||\w\(.*\)\s*[;{]?\s*$)""")
        val kr=lines.count(kw::containsMatchIn).toFloat()/lines.size
        val sr=lines.count(sym::containsMatchIn).toFloat()/lines.size
        val indent=lines.count { it.startsWith("  ")||it.startsWith("\t") }.toFloat()/lines.size
        val score=.5f*kr+.35f*sr+.15f*indent
        return if(score>=.4f&&(kr>=.2f||sr>=.5f)) minOf(.97f,.6f+score*.6f) else 0f
    }
    private fun inside(t:String):Set<ClipKind> = buildSet {
        if(phoneInside.containsMatchIn(t)) add(ClipKind.PHONE)
        if(url.containsMatchIn(t)) add(ClipKind.URL)
        if(ip.findAll(t).any { validIp(it.value) }) add(ClipKind.IP)
        if(email.containsMatchIn(t)) add(ClipKind.EMAIL)
    }
    fun analyze(raw:String):ClipInfo {
        val t=normalize(raw); if(t.isEmpty()) return ClipInfo(ClipKind.TEXT,1f,"空内容")
        val found=inside(t)
        fun hit(k:ClipKind,s:Float,why:String)=if(s>=minScore) ClipInfo(k,s,why,found-k) else ClipInfo(ClipKind.TEXT,1f,"把握不足：$why",found)
        val one=t.length<=300&&!t.contains('\n')
        if(one&&urlWhole(t)) return hit(ClipKind.URL,.98f,"网址整条匹配")
        if(one&&ip.matches(t)&&validIp(t)) return hit(ClipKind.IP,.98f,"IPv4格式校验")
        if(one&&email.matches(t)) return hit(ClipKind.EMAIL,.98f,"邮箱格式")
        if(t.length<=300&&phone.matches(t)) return hit(ClipKind.PHONE,.97f,"整条电话号码")
        if(one) {
            val d=t.replace(" ","").replace("-","")
            if(d.length==18&&idCard.matches(d)&&idOk(d)) return hit(ClipKind.ID_CARD,.99f,"身份证校验位正确")
            if(d.length in 16..19&&d.all(Char::isDigit)&&d[0] in '3'..'6'&&luhn(d)) return hit(ClipKind.BANK_CARD,.95f,"银行卡Luhn校验")
            if(plate.matches(t.uppercase())) return hit(ClipKind.PLATE,.95f,"车牌格式")
            if(t.length<=60&&codeWord.containsMatchIn(t)&&codeNumber.containsMatchIn(t)) return hit(ClipKind.VERIFY,.95f,"验证码文本")
            if(pureDigitsAsVerify&&t.all(Char::isDigit)&&t.length in 4..8) return hit(ClipKind.VERIFY,.7f,"纯数字短码")
            if(express.matches(t.uppercase())) return hit(ClipKind.EXPRESS,.9f,"快递单号格式")
        }
        val code=codeScore(t); if(code>=minScore) return hit(ClipKind.CODE,code,"代码结构打分")
        val addr=addressScore(t); if(addr>=minScore) return hit(ClipKind.ADDRESS,addr,"地址特征打分")
        return ClipInfo(ClipKind.TEXT,1f,"普通文本",found)
    }
    fun classify(raw:String)=analyze(raw).kind
    fun isSensitive(kind:ClipKind)=kind in setOf(ClipKind.PHONE,ClipKind.ID_CARD,ClipKind.BANK_CARD,ClipKind.VERIFY)
    fun maskForDisplay(raw:String,kind:ClipKind):String {
        val t=normalize(raw);val d=t.filter(Char::isDigit)
        return when(kind){ClipKind.PHONE->if(d.length>=11)d.takeLast(11).let{it.substring(0,3)+"****"+it.substring(7)}else t
            ClipKind.ID_CARD->d.take(6)+"********"+t.takeLast(4)
            ClipKind.BANK_CARD->"**** **** **** "+d.takeLast(4)
            ClipKind.VERIFY->t.replace(Regex("""\d"""),"•")
            else->t}
    }
}