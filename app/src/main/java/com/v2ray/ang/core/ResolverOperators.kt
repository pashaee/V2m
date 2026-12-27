package com.v2ray.ang.core

/**
 * C-002: which **operator** a resolver address belongs to.
 *
 * Two addresses of one operator share a network path and an operator, so they cannot confirm each other: an
 * answer both of them return is one vote, not two. This is the single source of truth for that rule — the decoy
 * chain ([DecoySniResolver]) and the bootstrap cross-validation ([DnsBootstrapPolicy]) both ask here.
 *
 * The table is explicit on purpose, never a prefix rule: the Radar and 403 resolvers overlap in
 * `10.202.10.0/24` yet they are different services, so a range guess would fold them into one voter. An address
 * that is not in the table is its own operator, which keeps the behaviour for user-configured resolvers
 * unchanged.
 */
internal object ResolverOperators {

    /** Operator id of each known resolver address; ids are stable, log-safe and carry no host name. */
    private val OPERATORS: Map<String, String> = mapOf(
        // Iran Telecommunication Company (ITC)
        "217.218.155.155" to "itc",
        "217.218.127.127" to "itc",
        // Shatel
        "85.15.1.14" to "shatel",
        "85.15.1.15" to "shatel",
        // Pishgaman
        "5.202.100.100" to "pishgaman",
        "5.202.100.101" to "pishgaman",
        // Shecan
        "178.22.122.100" to "shecan",
        "185.51.200.2" to "shecan",
        // Electro
        "78.157.42.100" to "electro",
        "78.157.42.101" to "electro",
        // Begzar
        "185.55.226.26" to "begzar",
        "185.55.225.25" to "begzar",
        // Radar
        "10.202.10.10" to "radar",
        "10.202.10.11" to "radar",
        // 403 (shares a /24 with Radar, a different service)
        "10.202.10.202" to "iran403",
        "10.202.10.102" to "iran403",
        // Google public DNS
        "8.8.8.8" to "google",
    )

    /** The operator [server] belongs to; an address outside the table is its own operator. */
    fun operatorOf(server: String): String {
        val value = server.trim()
        return OPERATORS[value] ?: value
    }

    /** True when both addresses belong to the same operator (the same address included). */
    fun sameOperator(first: String, second: String): Boolean =
        operatorOf(first) == operatorOf(second)

    /** How many independent operators a list of resolver addresses represents. */
    fun distinctOperatorCount(servers: List<String>): Int =
        servers.map { operatorOf(it) }.distinct().size
}
