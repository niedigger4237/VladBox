# Architecture debt checkpoint 01

Base: 027f96d1b4187f5d28f636eacf81f774c41e6584.

- Manifest: the only textual differences from e858a4f3 are the application localeConfig attribute and disabled/non-exported AppCompat locale metadata service. The check derives precisely these additions from the old manifest and rejects all other differences.
- TempDatabase: after namespace/application renaming, the only source difference is the processCoroutineScope import move from ktx to util.coroutines. The check preserves the entire in-memory builder, Room version, entities, DAO and executor.
- Legacy identifiers: MainActivity at d3a12f1 has two negative comparisons against the stable registered RootService class. Current MainActivity consolidates the comparison in rootRecoveryIdle, also used by acceptsRootRecovery. The expected inventory replaces the exact two historical lines with the exact current line; all other identifiers remain fenced.

Verification: exact source comparisons for manifest and TempDatabase; inspection of the historical/current RootService guards and surrounding recovery code. Full Python scripts and Android/JVM suites have not run in a local repository environment. These targeted corrections do not establish that the three complete scripts or all 106 checks pass. Other mismatches, notably persistent storage comparisons, remain to be examined. No snapshot hashes were replaced wholesale. No application source was edited.
