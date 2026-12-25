# Languages roster migration

Build adds the languages and their ancestor families from [Glottolog 5.4](https://zenodo.org/records/24104033).
It also keeps the existing selections of Wikidata language and family cards. The catalogue
supplies the family tree for the records it matches. Build uses a clear Wikidata match as
the card ID, so a link by Wikidata QID still works. A catalogue record without a clear match
uses its own Glottocode. The Build log lists conflicting matches for review.
The [Glottolog 5.4 release](https://doi.org/10.5281/zenodo.18840935) is by Harald
Hammarström, Robert Forkel, Martin Haspelmath and Sebastian Bank, licensed under
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

**Location** marks the representative point in Glottolog's release on a Natural Earth map.
The image is saved with the language and browsable offline. The **Glottolog map** link opens
the interactive source map.

The Languages project started with the 450 named rows in the legacy
[Languages list](../../language/languages.tsv). Their English Wikipedia article
titles resolved to 432 distinct Wikidata items. The **Existing Wikidata languages**
selection keeps the language roster. The **Wikidata family branches of the legacy
roster** selection keeps the families identified in that migration. Build reads
language details and direct [subclass of statements (P279)][model] from Wikidata.
It derives family members and child groups by reversing those links.

The reviewed roster now includes 73 additional official-language targets from
Countries. Each has a distinct ISO 639-3 code or Glottocode and a Wikidata type
consistent with a language or language variety. Eighteen candidates still need
review of their identity or type. Languages with no direct link to a selected
family stay in the Language list.

Languages publishes **All languages**. Countries keeps the official and spoken
language relationships it acquires, with the language name and identity. A relationship
opens the saved Language card when available. It can also open a matching group in
Languages, such as Pamir. If neither is available, the name appears as plain text.
Languages reads the corresponding country links from the saved Countries statements.
If several Wikidata items share one code, a unique item supported by both the
Glottocode and ISO 639-3 code can resolve the match. Competing matches remain in
the Build log for review.

For the Papua New Guinea comparison, both codes support the existing Countries
links for Angal, Barikewa and Northeast Kiwai. Asaro'o still shares a Wikidata
item with another Glottolog record. Glottolog also lists
[Amam](https://glottolog.org/resource/languoid/id/amam1246) in Papua New Guinea.
Amam already has a Language card and is a candidate for an additional spoken
language link.

## Pamir regional group

The **Regional language groups** template uses Wikidata's Pamir item (Q1772864)
for the group description. The scholarly lists supply the membership of this
regional group at the level of individual Language cards. Wikidata's direct
subclass statements also include subgroups such as Sanglechi-Ishkashimi and
Yidgha-Munja, which do not identify individual members. Each card keeps its
Glottolog family. Open **Membership evidence** to see the publication for each
selection.

Pamir includes the existing Ishkashimi language card `glottolog:ishk1246` on
the evidence of Edelman and Dodykhudoeva (p. 95). ISO 639-3 `isk` identifies
the loaded language. Wikidata Q33419 records Glottolog's dialect code
`ishk1244`, so the cross-source identity remains in catalogue review.

The 18 December Build retained Condamine-Upper Clarence Bandjalang in the
Language class under `glottolog:cond1242` and reported its match to Wikidata's
Githabul (Q48987680) for review. The language still has ISO 639-3 `gih`.
The change in the published Wikidata identifiers is independent of Pamir.

## Shared article review

ISO 639-3 codes and Glottocodes are evidence about the scope of the record. Some
legacy pairs inherited the same codes from a shared infobox even though they
refer to different languages.

| Legacy entries | Wikidata result | Evidence or decision |
| --- | --- | --- |
| North Slavey / South Slavey | [North Slavey][north] and [South Slavey][south] | Distinct ISO 639-3 codes `scs` and `xsl` and Glottocodes `nort2942` and `sout2959`. The old article supplied the shared `den` code. |
| Marma / Rakhine | [Marma][marma] and [Arakanese][rakhine] | `rmz` / `marm1234` and `rki` / `rakh1245` identify separate languages. |
| Castilian / Spanish | [Spanish][es] | Shared `spa` and `stan1288`. The old entries used the whole Spanish article. |
| Assyrian / Assyrian Neo-Aramaic | [Assyrian Neo-Aramaic][aii] | Both rows used the same article and `assy1241`. Wikidata gives the specific ISO code `aii`. |
| Central Thai / Thai | Thai (Q9217) | Shared `tha` and `thai1261`. |
| Chewa / Chichewa | Chewa (Q33273) | Shared `nya` and `nyan1308`. |
| Fula / Fulfulde | Fula (Q33454) | Both rows use the same broad record, `ful` and `fula1264`. |
| Kamtapuri / Rangpuri | Rangpuri (Q3241618) | Shared `rkt` and `rang1265`. |
| Mandarin / Mandarin Chinese | Mandarin Chinese (Q9192) | Shared `cmn` and `mand1415`. |
| Maninka / Maninke | Maninka (Q36186) | Shared `mane1267`. |
| Manipuri / Meitei | Meitei (Q33868) | Shared `mni` and `mani1292`. |
| Mooré / Moré | Mooré (Q36096) | Shared `mos` and `moss1236`. |
| Odia / Oriya | Odia (Q33810) | Both rows used `ori` and `macr1269` for the same article. The linked item uses `ory` and `oriy1255`. |
| Sesotho / Sotho | Sesotho (Q34340) | Shared `sot` and `sout2807`. |
| Turkmen / Turkmeni | Turkmen (Q9267) | Shared `tuk` and `turk1304`. |
| Sami / Sami languages | Sámi (Q56463), a family group | Shared family Glottocode `saam1281`. |
| Berber / Tamazight | Berber (Q25448), a family group | Both rows use the family Glottocode `berb1260`. Which specific variety the second name might refer to is open for review. |
| Shangani / Tsonga | Tsonga (Q34327) | Both rows use `tso` and `tson1249`. A separate identity for Shangani remains open for review. |

Two other rows had a broad article but enough information to choose a language.
Greek uses [Modern Greek][el], with ISO codes `el` and `ell`. Kassonke uses
[Kassonke][kao], identified by `xaas1235`. Their broader items remain family
groups where reached by the source links.

[model]: https://www.wikidata.org/wiki/Wikidata:WikiProject_Languages/Data_model#subclass_of_(P279)
[north]: https://www.wikidata.org/wiki/Q20628
[south]: https://www.wikidata.org/wiki/Q28552
[marma]: https://www.wikidata.org/wiki/Q21403256
[rakhine]: https://www.wikidata.org/wiki/Q3450749
[es]: https://www.wikidata.org/wiki/Q1321
[aii]: https://www.wikidata.org/wiki/Q29440
[el]: https://www.wikidata.org/wiki/Q36510
[kao]: https://www.wikidata.org/wiki/Q36905
