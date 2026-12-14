# 7B.3 · Native weighted Auto Select

The application pins NF Core fb819640277cd820264099dd53669969911ff1f4 for both embedded VPN and ROOT. The group remains a per-connection outbound. Its selected member belongs to the connection chain. The group has no persistent current server and introduces no new counter, probe loop, direct route or connection migration.

## Compatibility boundary

[XTLS configuration loader](https://github.com/XTLS/Xray-core/blob/main/infra/conf/router_strategy.go) registers empty settings for random and roundRobin. [Routing documentation](https://github.com/XTLS/Xray-docs-next/blob/main/docs/en/config/routing.md) describes costs under leastLoad. Neither establishes a matching weighted scheduler, tie policy, defaults or eligibility for an external dialect. The Xray adapter continues to reject weightedRandom and weightedRoundRobin as unsupported strategies and weights in random or roundRobin settings as unsupported settings. Future adapters need a versioned upstream reference and equivalent test vectors. No XHTTP admission or user weight editor is added.

## Wire format

Example fields in an auto_select outbound with member tags a, b and c (c defaults to one).

```json
{
  "strategy": "weightedRoundRobin",
  "weights": [{"tag":"a","weight":5},{"tag":"b","weight":2}]
}
```

The other accepted weighted strategy is weightedRandom. The array must be nonempty, with unique exact original tags. Unknown tags and weights outside 1..1,000,000 fail validation. Only integers are allowed. The total including defaults cannot exceed 1,000,000,000. These limits allow a millionfold ratio and leave ample signed 64-bit headroom even for 1,024 members. No weight expansion occurs. The native optional slice treats JSON null as omitted. Unweighted strategies reject non-nil weights including an empty array. The Android definition reader rejects null.

Android reserves AutoSelectBean definition version 2 for native weighted semantics. The saved strategy object contains only type and the array is a sibling named weights. SelectionWeights validates before runtime tag allocation and materializes defaults in member order. Plan checks the ordered tag binding. AutoSelectRuntime emits the native string and array. Details show the effective weight by member index without exposing provider tags. Existing definitions remain v1. The Kryo envelope, Room 10, subscription and backup containers stay unchanged. Old readers reject v2, so retain a pre-upgrade backup before downgrading. No public path translates an unverified external dialect into v2.

## Selection

Both strategies reuse the random/roundRobin eligibility rule. Unobserved members participate. A current report consisting entirely of failures excludes a member. Expired observations follow the existing observer snapshot policy. TCP and UDP capabilities apply first. A pool with no candidates fails closed and can trigger the existing retry path.

* Smooth weighted round robin starts with zero credits. Add each eligible weight, choose the largest credit (first in declared member order on ties), and subtract the eligible total from the winner. For 5,2,1 the first eight choices are A B A A C A B A. Credits sum to zero. After debit the winner stays above minus the total, bounding every credit by the member count times the total.
* Weighted random draws uniformly in [0,total) with Go math/rand/v2.Int64N and selects the corresponding half-open interval. The probability is weight/total. No random state is retained by the group. A seeded PCG test produced 50,050 / 19,945 / 10,005 over 80,000 draws. All eight integer boundaries are tested separately.

Smooth state is independent per network. A generation is the ordered eligible vector seen at dispatch. Identical vectors retain credit, changed or empty vectors discard it. InterfaceUpdated resets both vectors. A pause blocks dispatch. A transient pool change entirely between decisions has no effect. New instances start empty. Status reads never advance generation. The lifecycle read lock precedes rotation and the observation snapshot. Dispatch releases both locks before dialing. Work and storage are O(eligible members) for selection, independent of the total weight.

## Regression gates

The Go group suite runs with the race detector and vet. The Kotlin contract retains 80 cases and adds two strategies across five modes. The native harness decodes full configurations, checks construction, removes listeners before startup, verifies Selector switching in alternating cases, then checks TCP and UDP including a full 19-decision smooth cycle for 14 members. It does not install device routes or exercise physical radio transitions.
