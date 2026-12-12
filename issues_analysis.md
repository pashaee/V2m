# CoreConfigManager.kt Issues Analysis

Critical issues found in CoreConfigManager.kt (1487 lines):

1. **Line 58-59: `!!` operator on potentially null value** - `serverConfig!!` from `MmkvManager.decodeServerConfig(guid)` 
2. **Line 636: `require()` throws exception** - If `resolvedOutbounds` is empty, throws IllegalArgumentException
3. **Line 622-627: Tun inbound without fallback** - If template lacks tun inbound, MTU never set
4. **Line 1000-1001: `error()` call could crash** - `error("Failed to clone inbound template")` throws Error
5. **Line 1048: Domain duplication** - `geositeCn + routingDomains` no deduplication
6. **Lines 871-876: Complex fallback tag logic** - Multiple edge cases for policy group fallback
7. **Line 1404-1411: Outbound tag fallback condition** - Doesn't handle all builtin tag cases
8. **Lines 926, 932: `error()` for missing assets** - Throws Error if assets missing
9. **Line 1138: `ArrayList<Any>`** - Loses type safety
10. **Lines 298-312: Partial socks credentials** - Falls to "noauth" without warning if only one set

Moderate issues: Complex `buildBalancerStrategy`, `postProcessForSpeedtest` clearing order, `needTun()` runtime dependency, etc.

Minor: Various `takeIf` patterns, type annotations, etc.