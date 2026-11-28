# Corroborated membership: deciding between Wikidata and Wikipedia

Status: proposal (not implemented). Changes directive 9's "a mention is a review candidate"
for one explicitly configured case; agree it before building.

## The problem

A collection field such as `DeityGroup.members` can be fed by several configured sources that
disagree. Today the reader settles each disagreement by hand with a curation correction. The
Egyptian gods project made two such decisions on 2026-11-28, and both followed one pattern:

| Group | Wikidata, on the group (P527 has part) | Wikidata, on the members (P361 part of) | Wikipedia infobox `Rendered.Members` | Decision |
|---|---|---|---|---|
| Ogdoad (Q265177) | the 8 | the same 8 | — | keep the 8 |
| Ennead (Q233458) | none | Nephthys, Mut | Atum, Shu, Tefnut, Geb, Nut, Osiris, Isis, Set, Nephthys | the infobox's 9; Mut out |

The question was never "is Wikidata or Wikipedia more reliable". Whole lists stated on the group
outranked piecemeal claims made by individual members, and agreement between independent sources
settled the rest. This note makes that rule a stored, visible field policy.

## Two kinds of claim

Every route or recipe that feeds a membership field makes one of two kinds of claim. The kind is
**stored on the route or recipe** (directive 13), shown in the field editor, and never inferred
from a property number or a name.

- **Group-side list** — an authored statement of the whole membership, made on the owner:
  Wikidata P527 on the group; the infobox Members row on the group's own article; a configured
  table column on the group's article.
- **Member-side claim** — an assertion made by one member about the owner: P361 or P463 pointing
  at the group.

## The policy

A membership field may opt into **Agreement and group-side lists decide; review the rest**. For
each owner, with links to unloaded entities set aside:

1. Group-side lists that agree are accepted (Ogdoad).
2. A single group-side list is accepted (Ennead's infobox).
3. A member-side claim corroborated by a group-side list is accepted (Nephthys).
4. An uncorroborated member-side claim is not added; it becomes a review item (Mut).
5. Group-side lists that disagree go to review. The decision is persisted (#587) and never asked
   again until one of the lists changes.
6. With no group-side list at all, member-side claims stand as today.

Without the opt-in, nothing changes: primary routes fill the field and evidence recipes propose.

## What it reuses

- **Route coverage** already records owner, field, route id, terminal entity and whether it was
  retained. It gains the route's claim kind; the policy reads coverage and never reconstructs a
  route from statement properties.
- **Build-time infobox links** (`WikipediaInfoboxBuildLinks`) already read the group-side
  Wikipedia list during Build through the shared acquisition and stop on conflicts. The policy
  generalises their conflict step rather than adding a second one.
- **Curation corrections** are the decision record. An automatic outcome writes the same kind of
  record a person writes, with its sources and its rule ("agreed", "single group-side list",
  "uncorroborated member-side claim"), so the instances view can say why Mut is absent and a
  later edit can override it.
- **Persisted review decisions** (#587) make rule 5 repeatable in unattended builds.

## Boundaries

- **Admission stays separate.** The policy decides which loaded entities are members. It never
  admits an entity: Nephthys still enters `EgyptianDeity` through an explicit population
  construct (`EnneadMemberAdmission`). A route links; it never admits (directive 3).
- **Agreement is not truth.** Infoboxes are sometimes copied from Wikidata and the reverse.
  Rule 5 keeps a person on real disagreements, and the report below says when the policy should
  not run unattended.
- **Declared, never guessed.** No claim kind, precedence or policy is inferred from a source's
  name, a property number or sampled values.

## Reporting

Each run reports, per field and owner class: owners decided by agreement, by a single group-side
list, by corroboration, sent to review, and left to member-side claims only. Across the
population this is the source-reliability measure: a field whose sources disagree for a large
share of owners is a field to review by hand, not to automate.

## Forcing tests

- Ogdoad and Ennead, from retained evidence, produce exactly today's hand decisions with no
  review item except Mut.
- Disagreeing group-side lists stop an unattended build at `AWAITING_DECISION`; a persisted
  choice lets the next build pass without asking.
- A route without a declared claim kind cannot be used by the policy (validation error), and
  the policy never changes a field that did not opt in.
