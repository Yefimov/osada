package org.osada.model

/** Bits of [Hex.sapperWorks]: the facilities engineers have built on a hex during the battle. */
object SapperWorks {
    const val BRIDGE = 1
    const val FORTIFICATION = 2
    const val PORT = 4
    const val STATION = 8

    /** A field supply depot (`rules/LogisticsReserves`); drawn while the hex still has one. */
    const val DEPOT = 16
}
