package app.grabador

/**
 * Where a number is from, offline. Spain: province of a landline by its 3-digit NXY prefix, mobile for 6xx and 7xx.
 * Source: CNMC, "Asignación de numeración geográfica" (2024), table of provincial prefixes, and its note that mobiles use
 * the ranges starting with 6 or 7: https://sede.cnmc.gob.es/sites/default/files/2024-12/Asignaci%C3%B3n_de_numeraci%C3%B3n_geografica.pdf
 * Other countries: ITU-T E.164 country codes (https://www.itu.int/pub/T-SP-E.164D), only the ones a Spanish/Romanian phone meets.
 */
private val PROVINCES: Map<String, String> = buildMap {
    fun p(name: String, vararg prefixes: String) = prefixes.forEach { put(it, name) }
    p("Álava", "945"); p("Albacete", "867", "967"); p("Alicante", "965", "966"); p("Almería", "850", "950")
    p("Asturias", "984", "985"); p("Ávila", "920"); p("Badajoz", "824", "924"); p("Barcelona", *(930..939).map(Int::toString).toTypedArray())
    p("Burgos", "847", "947"); p("Cáceres", "827", "927"); p("Cádiz", "856", "956"); p("Cantabria", "842", "942")
    p("Castellón", "864", "964"); p("Ciudad Real", "826", "926"); p("Córdoba", "857", "957"); p("A Coruña", "881", "981")
    p("Cuenca", "969"); p("Girona", "872", "972"); p("Granada", "858", "958"); p("Guadalajara", "949")
    p("Gipuzkoa", "843", "943"); p("Huelva", "859", "959"); p("Huesca", "974"); p("Baleares", "871", "971")
    p("Jaén", "853", "953"); p("León", "887", "987"); p("Lleida", "873", "973"); p("Lugo", "882", "982")
    p("Madrid", "815", *(910..919).map(Int::toString).toTypedArray()); p("Málaga", "851", "951", "952"); p("Murcia", "868", "968")
    p("Navarra", "848", "948"); p("Ourense", "988"); p("Palencia", "979"); p("Las Palmas", "828", "928")
    p("Pontevedra", "886", "986"); p("La Rioja", "841", "941"); p("Salamanca", "823", "923"); p("Santa Cruz de Tenerife", "822", "922")
    p("Segovia", "921"); p("Sevilla", "854", "954", "955"); p("Soria", "975"); p("Tarragona", "877", "977")
    p("Teruel", "978"); p("Toledo", "825", "925"); p("Valencia", "860", "960", "961", "962", "963"); p("Valladolid", "883", "983")
    p("Bizkaia", "846", "944", "946"); p("Zamora", "980"); p("Zaragoza", "876", "976")
}

/** Longest match first (+351 before +3). */
private val COUNTRIES = listOf(
    "351" to "Portugal", "352" to "Luxemburgo", "353" to "Irlanda", "359" to "Bulgaria", "373" to "Moldavia", "380" to "Ucrania",
    "212" to "Marruecos", "213" to "Argelia", "376" to "Andorra", "1" to "EE. UU. o Canadá", "7" to "Rusia",
    "30" to "Grecia", "31" to "Países Bajos", "32" to "Bélgica", "33" to "Francia", "36" to "Hungría", "39" to "Italia",
    "40" to "Rumanía", "41" to "Suiza", "43" to "Austria", "44" to "Reino Unido", "45" to "Dinamarca", "46" to "Suecia",
    "47" to "Noruega", "48" to "Polonia", "49" to "Alemania", "52" to "México", "54" to "Argentina", "57" to "Colombia",
    "58" to "Venezuela", "90" to "Turquía",
).sortedByDescending { it.first.length }

/** "Zaragoza · fijo", "España · móvil", "Rumanía · móvil", "Francia"; null for a number it cannot place. */
fun place(number: String?): String? {
    val n = number?.filter { it.isDigit() || it == '+' } ?: return null
    val intl = when {
        n.startsWith("+") -> n.drop(1)
        n.startsWith("00") -> n.drop(2)
        else -> null
    }
    val national = if (intl == null) n else intl.removePrefix("34").takeIf { intl.startsWith("34") } ?: return foreign(intl)
    if (national.length != 9) return null
    return when (national[0]) {
        '6' -> "España · móvil"
        '7' -> if (national[1] in '1'..'4') "España · móvil" else null
        '8', '9' -> when {
            national[1] == '0' -> "España · número especial" // 800/900 and other N0Y ranges are not geographic
            else -> PROVINCES[national.take(3)]?.let { "$it · fijo" } ?: "España · fijo"
        }
        else -> null
    }
}

private fun foreign(intl: String): String? {
    val (code, name) = COUNTRIES.firstOrNull { intl.startsWith(it.first) } ?: return null
    // Romania: domain 07 = mobile, 02 and 03 = fixed (ANCOM, https://sitevechi.ancom.ro/en/print/numbering_134 and http://ancom.org.ro/national-numbering-plan_1300)
    if (code == "40") return if (intl.getOrNull(2) == '7') "Rumanía · móvil" else "Rumanía · fijo"
    return name
}
