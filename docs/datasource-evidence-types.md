# Datasource evidence types and uses

**Status: adopted for text-source declarations; proposed elsewhere.** The Text sources
Overview is the first use of the four questions below (see [#128](https://github.com/ggyepesi/quiz/issues/128)).

A datasource is not itself an evidence type. Wikipedia can supply a literal
infobox value, a cited passage, a table, or an editorial category. MANTO and Wikidata both
supply structured assertions, but their assertions answer different questions. Classify the
output of the **configured operation**, not the brand, endpoint, or file format.

The [MANTO Argonauts pilot](manto-argonauts-pilot.md) is the forcing example. A MANTO tie
and a Perseus passage can cite the same ancient text. One tells us how a modern editor
modeled it; the other lets us read the wording. Counting them as two independent votes
would make the same source look more reliable merely because we acquired it twice.

## Four separate questions

1. **Form: what can be read without interpretation?** An identity record, scalar value,
   set or list, structured document, cited passage, or attributed assertion. Keep the
   source's actual structure: qualifiers, row or section locations, role slots, and links.
   XML, JSON, and HTML describe transport, not what the data means.
2. **Scope: what does the query start from, and what can it return?** A population rule
   can discover entities without first naming them. An owner-bound query starts from a
   known item, article, or work. A query can also discover source records from a citation
   or search term without establishing domain membership. State the input selector, the
   result unit, and the limit together.
3. **Support: what is it evidence for?** A direct field value, a whole list as stated by
   its owner, one membership assertion, a mention, a text's wording, or an assertion
   attributed to an author or editor. Judge support for the **particular target use**:
   exact citation or revision, directness, resolved identity, completeness of the answer,
   whether other evidence agrees, and whether it is known to share an origin. Preserve
   qualification and uncertainty instead of assigning a global reliability score. Rank is a
   source preference, not proof;
   a table can be explicitly incomplete, and a structured claim can still be an inference.
4. **Permission: what may the project do with it?** Retain and inspect; fill an explicitly
   typed field; link a compatible loaded instance; propose a change for review; or admit
   an instance through an explicitly configured population rule or accepted proposal.
   Permission comes from the binding's slot and effect plus the field's decision policy,
   never from form, a provider name, or a high score. Discovery never grants permission.
   **Reuse rights are separate from permission to change the domain.** Record the licence
   or terms for the material actually read: the edition, release, or individual asset, not
   just the provider. For example, the [MANTO data release](https://zenodo.org/records/22239985)
   is CC BY-NC 4.0; the [Frazer TEI edition used in the pilot](https://github.com/PerseusDL/canonical-greekLit/blob/master/data/tlg0548/tlg001/tlg0548.tlg001.perseus-eng2.xml)
   is CC BY-SA 4.0. The proposed checks would apply at the action the terms govern, whether
   retaining material, serving it through the web app, or redistributing it in a snapshot.
   The app does not enforce these terms today.

## Discovery and query scope

The **Available today** column distinguishes configurable operations from interactive tools
and proposed capabilities. Supplying identities is shown separately from discovering them.

| Scope | Input → result | Examples and boundaries | Available today |
|---|---|---|---|
| Supplied population (not discovery) | Explicit QIDs or a saved population selection → those source identities | The caller supplies the member identities. Fetching records for those identities does not discover additional members. | Configurable: explicit QIDs and referenced population selections. |
| Population discovery | A membership condition or named category → matching source identities or member records | A Wikidata statement query finds items without first naming the candidates. A Wikipedia category enumerates its direct member articles: an editorial list, not a typed entity query. Resolving articles to QIDs and admitting them are separate steps. | Configurable: Wikidata statement membership and direct Wikipedia category members. |
| Known-owner inspection | Selected QIDs or corresponding article titles → facts or structures for each owner | Ask Wikidata for selected entities' statements, or inspect selected Wikipedia pages for infobox rows, sections, links, or tables. Wikipedia can show which **selected pages** have a structure; that isn't a search for every entity with that property. | Configurable: Wikidata field reads; Wikipedia infobox values and article introductions; Pageviews; the configured Find data recipes over retained article structures (infobox row links, sentence links, table columns and rows, passages). Interactive: Wikidata statement and retained article inspection in Discovery. |
| Document or edition scope | A known article, explicit page list, or edition and chapter → authored blocks or cited excerpts | Perseus can read a configured edition and chapter and enumerate its numbered sections. That answers “what is in this chapter?”, not “find all stories about this figure.” An inspected chapter doesn't establish coverage of the rest of the corpus. | Configurable: text sources (exact Perseus chapters, Wikisource and Wikipedia pages). |
| Indexed search | Text, label, or identifier → bounded candidates | Wikidata text search and a library's text or catalog search help find useful starting points. A result is not proof of fit or completeness. MANTO's citation search nominated ties in the pilot; only their structured source references established which citations they carried. | Interactive: the Met's search → detail (a configured provider, run from Discovery); Wikidata entity search in Explore. MANTO offers a fixed Argonauts citation pilot in Discovery, not a configurable search. |
| Related-record or graph discovery | Known seeds or a citation, plus configured relations and limits as applicable → connected source records or candidates | MANTO can find asserted roles through a passage or entity; Wikidata can follow a configured relation from known seeds and reach additional candidates; Met and Commons can return related catalog or media records. The result may be an assertion, artwork, or candidate—not necessarily a domain entity. Show the direction, depth or record cap, and what was cut off. | Configurable: Wikidata relation routes and graph constraints. Interactive: Met tagged artifacts (the same configured provider, run from Discovery) and Commons depictions. MANTO shows the fixed pilot's source-native assertions and candidate links in Discovery. |

In **Discovery → Publications → Preview museums and collections**, choose the work types and the property that names their collection. The preview ranks named collections by recorded works. Each card shows its Wikidata types, websites and outbound statement count, which can also be used to sort the shortlist. Select institutions to preview their creators with the existing holdings reader, or supply page links to review their member lists. The creator preview shows each displayed candidate's holdings evidence and outbound statement count. These choices last for the Discovery session.

In **Discovery → Publications → Read member lists from web pages**, enter the HTTPS page links and the Wikidata types of groups to look for. The preview reads page text for phrases such as “members of [group] (names)” and “[group] (including names)”. It compares the cited names with Wikidata’s member of (P463) and has part (P527) statements. If exactly one group with a shared name has an overlap, it is shown as a candidate. The preview keeps every name in the member list and links to the cited pages and matching Wikidata statements.

In a saved project, **Review member list** checks the named people against Wikidata and the selected class. Choose at most one identity per name. For a ranked population, **Approve selected for Build** saves the selected identities and their citations in project curation for the next Build. They count toward the population limit. For other populations, **Accept selected for generation** opens a plan for those identities. After the run, **Accept and save** adds the reviewed cards and saves one reviewed admission for each accepted person in the domain curation. Every later Build acquires those people and keeps the page links and cited passages in **Sources**.

These are **scopes of operations**, not exclusive classes of providers: the same provider
can offer population discovery and known-owner inspection. In a plan, show scope in plain
language: **“Inspect 156 loaded deity articles for an infobox row”** isn't **“find all
Egyptian deities.”** Also keep the scope of reading separate from **Applies to**, which
names the owners whose values may change. Sampling and truncation must be visible so a
reader can tell *not found here* from *not found anywhere*.

## Starting classification

| Source operation | Native form and what it supports | What we can automate without silently interpreting it |
|---|---|---|
| Wikidata identity, labels, aliases | Entity ID and labeled names in requested languages. A label or alias is not an identifier. | Materialize identities from a configured population; automatically fill declared names. Don't match two records solely because the names agree. |
| Wikidata statement or relation route | Typed claims with ranks and qualifiers, or the retained statement path proving a route reached its endpoint. A route is not automatically a domain statement. | Read the configured property, keep qualifiers, and fill or link through the declared mapping. Retain source conditions. Resolve population admission only through its own construct. |
| Wikipedia sitelink and category | A page correspondence and editorial grouping. A category can contain things other than the domain class. | Resolve the page; use a category as a population source only when explicitly chosen and bounded, with unresolved pages reported. Don't infer a class from arbitrary category presence. |
| Wikipedia rendered infobox | Named row containing a scalar, links, or a list. `Symbol` can supply the wording printed on the page; `Members` may be a group-side list. | Read the configured row; project a scalar through a primary binding if intended. Exact compatible links can become proposals or be handled by an explicit Build policy. Missing rows, ambiguous links, and conflicting values aren't the same outcome. |
| Wikipedia sections, lists, and tables | Retained article blocks, labeled rows/columns, and nested lists at an exact revision. Authorial grouping and links are distinct from our inferred relations. | Retain and project the chosen structures without reparsing their flattened text. Project exact cells/links through a configured recipe; review ambiguous row interpretations and any proposed new record. |
| Wikipedia article prose; Perseus or Wikisource passage | Wording at a revision or a precise edition citation. An occurrence of a name supports a mention, not necessarily participation, ownership, parentage, or membership. | Acquire bounded text, keep the original locator, suggest compatible loaded names for review. Never silently turn mentions into relations or prose into episode instances. |
| MANTO tie | An assertion with a predicate, named roles and one or more ancient-source citations; it may be interpretive, uncertain, duplicated or at odds with another account. | Automatically read source-native roles, retain the record and its citations, and propose an exact compatible link where the source supplies one unambiguous QID. Review mapping to domain relations or `Episode`; keep alternative accounts separate. |
| DBpedia resource property | A structured resource value. When extracted from Wikipedia it is another projection of that source, not independent confirmation of the infobox. | Fill a declared typed value or suggest a compatible link only after explicit resource correspondence. Preserve the extraction/source locator when available. |
| Met Collection record or Commons depiction | A separate catalog or media record with metadata and, where available, an explicit relationship to a depicted entity. | Show exact tagged records and linked source metadata. Don't turn a depiction into a claim that the depicted event occurred or that the object belonged to the figure. |
| Pageviews or another measured indicator | A value for a specified subject, window, and method. It measures the signal, not the subject's objective importance. | Fill a declared metric field with its window and source; distinguish a valid zero, unavailable data, and provider failure. Don't use the number as admission or rank unless explicitly configured. |

## Policy and UI

In ModelBuilder or Unified Workbench, select a declaration under **Text sources**, then open
**Overview**. It describes the configured edition or pages using the four questions above and
shows how the first configured location would be divided, with illustrative citation numbers
for a Perseus chapter. It reads only applied configuration: selecting it does not fetch texts,
apply edits, or start Find data. To edit the declaration, use **Definition** in ModelBuilder.

- **Show the source's effect once.** Use the existing binding description for **Reads**,
  **Runs during**, **May change**, and **Applies to**. Extend it with what the operation's
  result supports or which discovery scope it accepts only when a consumer needs that
  distinction. Don't add form or confidence
  fields for every binding just to fill out the table. The operation knows its native output;
  the author declares the intended role if that output admits more than one use.
- **Measure, don't guess reliability.** Show separate counts for coverage, exact compatible
  matches, ambiguities, absence, conflicting assertions, and provider failure. A reader can
  inspect the supporting records. A category with broad coverage and a cited excerpt with
  narrow coverage are not competitors unless they answer the same field question.
- **Automatic acquisition is not automatic acceptance.** Reading and retaining evidence can
  happen during a configured activity. An automatic domain decision needs a named policy.
  Apply the [corroborated-membership policy](corroborated-membership.md#the-policy) to membership;
  don't invent a generic vote count. Under that proposed policy, a recorded shared origin counts
  once. Evidence with unknown provenance may count as agreement; that is not proof of
  independence. Keep provider failure separate from examined-empty and retain the applied
  decision so Build repeats it only on unchanged evidence.
- **Keep the original shape where it matters.** Use the shared actions, logging, cancellation,
  ObjectView, and review lifecycle without requiring every provider to have the same query
  grammar. The same retained document or record serves every later use. A relationship with
  roles and citations is not a passage with extra strings and doesn't belong in a scalar row.

The [first MANTO UI slice](manto-argonauts-pilot.md#run-the-read-only-pilot) reads a bounded set
of **assertions**, shows their roles and exact citations, and reports candidate links to loaded
instances by their published QID. Perseus remains the **passage reader** that opens the ancient evidence. The pilot
does not admit instances, fill fields, or change `Episode`.
