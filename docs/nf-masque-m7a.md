# M7A — Android MASQUE integration baseline

The original experimental M5 core diverged from the Hub's pinned core:
it was 6 commits ahead and 14 behind. Do not replace the Hub pin directly.
All 23 changed MASQUE paths matched the pre-M1 blob in the Hub baseline;
the M1–M5 changes were transplanted onto 5b98d486532696626706ee117dca56e3384bef2e
as 5d8ad58fa6050d0d8defd7ed90810eaabb9b2b19. Existing fixes remain intact.

Both standalone ROOT and embedded VPN builds now use the same reviewed
experimental pin with with_masque. Import WP Toolkit H2/H3/Auto JSON as a
managed Custom Outbound (ConfigBean). No Room schema change. Validate
the static credential envelope at import and managed build; core validates
actual P-256 DER. Reject registration profiles, insecure and conflicting flags.
The existing JSON editor permits manual changes; a dedicated native profile
model and field editor, transport labels and capabilities, generator integration,
and on-device VPN/ROOT mode tests are subsequent M7 steps.
No live connectivity or stable release claim is made here.
