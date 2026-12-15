package com.myAllVideoBrowser.util

import java.time.LocalDate

object PublicationDates {
    fun fromJavascript(result: String): String = runCatching {
        val outer = com.google.gson.JsonParser.parseString(result)
        val values = if (outer.isJsonPrimitive && outer.asJsonPrimitive.isString)
            com.google.gson.JsonParser.parseString(outer.asString) else outer
        if (!values.isJsonArray) return@runCatching ""
        val dates = values.asJsonArray.mapNotNull { value ->
            if (value.isJsonPrimitive) normalize(value.asString).takeIf { it.isNotBlank() } else null
        }
        // Visible publication day remains authoritative; enrich only that same day.
        val first = dates.firstOrNull() ?: return@runCatching ""
        dates.filter { it.take(10) == first.take(10) }.maxByOrNull { it.length }.orEmpty()
    }.getOrDefault("")

    fun updatedDate(previous: String, values: String): String? {
        val date = fromJavascript(values)
        if (date.isEmpty() || date == previous) return null
        if (date.length < previous.length && date.take(10) == previous.take(10)) return null
        return date
    }

    val JAVASCRIPT = """
        (function(){
            var values=[],scope=document.querySelector('article,.post,.entry')||document;
            scope.querySelectorAll('.post-meta,.entry-meta,.article-meta,.post-info,time').forEach(function(e){
                if(e.innerText)values.push(e.innerText);
            });
            document.querySelectorAll('meta[property="article:published_time"],meta[itemprop="datePublished"],meta[name="date"]').forEach(function(e){values.push(e.content||'');});
            scope.querySelectorAll('time[datetime]').forEach(function(e){values.push(e.getAttribute('datetime'));});
            document.querySelectorAll('script[type="application/ld+json"]').forEach(function(e){
                try{var data=JSON.parse(e.textContent);function read(v){
                    if(Array.isArray(v)){v.forEach(read);return;}
                    if(!v||typeof v!=='object')return;
                    if(v.datePublished)values.push(v.datePublished);
                    if(v['@graph'])read(v['@graph']);if(v.mainEntity)read(v.mainEntity);
                }read(data);}catch(_){}
            });
            return JSON.stringify(values);
        })()
    """.trimIndent()

    fun normalize(value: String): String {
        val match = Regex("(20\\d{2})\\s*[年/.-]\\s*(\\d{1,2})\\s*[月/.-]\\s*(\\d{1,2})(?:\\s*日)?(?:[T\\s]+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?").find(value) ?: return ""
        return runCatching {
            val date = LocalDate.of(match.groupValues[1].toInt(), match.groupValues[2].toInt(), match.groupValues[3].toInt())
            val hour = match.groupValues[4].toIntOrNull()
            val minute = match.groupValues[5].toIntOrNull()
            val second = match.groupValues[6].toIntOrNull()
            when {
                hour == null || minute == null -> date.toString()
                hour !in 0..23 || minute !in 0..59 || second != null && second !in 0..59 -> ""
                second != null -> "%s %02d:%02d:%02d".format(java.util.Locale.ROOT, date, hour, minute, second)
                else -> "%s %02d:%02d".format(java.util.Locale.ROOT, date, hour, minute)
            }
        }.getOrDefault("")
    }
}
