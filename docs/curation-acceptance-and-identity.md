# Accepting curated data: classes, identities and configuration

Status: agreed on [#603](https://github.com/ggyepesi/quiz/issues/603), 2026-12-01. The
reviewed-admission path and the membership baseline are implemented; the identity register
and the same-label rendering rule are agreed but not built yet.

The question behind this note: a user who notices that Ennead has too few members should be
able to find evidence and accept it without editing a class. What may an acceptance change,
who decides, and how does a clean Build reproduce it?

## Configuration is the user's

Classes, subclasses, fields, identities and changes to existing configuration are made only
with the user's agreement, given in one of two ways:

- **per item** — the UI proposes the change and the user confirms it;
- **in advance** — the user configures a pattern that pre-approves a defined kind of change
  (for example, a class of a given shape when enough similar candidates are found). The pattern
  is itself configuration: visible, editable and removable. Every change it makes is recorded
  as made by that pattern.

The UI may help in any useful way, including proposing or creating classes and fields, but only
under one of those agreements. This is the same rule as for data: an unattended Build needs
complete decisions or a declared non-interactive policy (directive 23), and the
[corroborated-membership policy](corroborated-membership.md) is that policy for membership.

A recipe the user configured may name its target class; that is the user's configuration.
`ClassicalPassage` (Perseus) and `Story` (Norse) are such classes: they model a datasource's
own units (a cited edition section, a numbered chapter). `MaatAssessorRecord` and
`CavernDeityEntry` were created by an agent session, not by the user (directive 11); their 38
accepted records are to be re-reviewed under the procedure below, and the classes retire unless
the user keeps them.

## Accepting a candidate

A source recipe — an infobox row, a table, a sentence, a passage — **nominates** candidates
with citations. When accepting one, the user assigns its class (existing, or created then) and
its identity; the UI pre-fills both from the row's links, a matching loaded instance or a
search. Rejecting a membership proposal never rejects the entity from the domain.

Curation stores only the decision: the typed identity, the class, the group and field it came
from, and the citation (`ReviewedAdmission`). It never stores fetched field values.

**Build acquires an admitted entity through Generate.** The reviewed identities are given to
the final Generate step as supplemental identities of their class — the same construct that
acquires accepted graph identities (directive 20). The entity therefore passes through the
whole ordinary pipeline, including kind classification and owned parts, and its fields come
from every datasource bound to its class. A changed set of admissions makes Generate stale with
that reason; an admission Generate fails to acquire stops Build as `INCOMPLETE` without
replacing the last complete output. The membership policy then links the entity like any other
loaded member; the policy itself never admits.

Admission currently accepts Wikidata identities into a local source class. Ennead's dedicated
admission graph and its two selections are retired in favour of one reviewed admission
(Nephthys, cited to the Ennead article's Members row).

### Reviewing accepted table records

In Unified Workbench, open **Build → Membership review → Review retained table rows** and
select a group. The review shows the exact saved table excerpts, the cited article revision,
and the class and identity currently used for each member. For Assessors of Maat it reads
“42 current members • 38 accepted table records • 4 linked instances with table evidence”.
A saved table contribution whose instance has left the group is counted on that line rather
than shown as a row. The button is available when the project has saved instances and retained
table evidence in curation, even after the recipe is removed.

**Confirm class and identity** records the selected row's current typed identity and evidence
in curation. Opening, confirming or closing the review leaves membership intact. A confirmation
does not make the saved Build stale. Rows with revised evidence can be reviewed again. Choosing
a replacement identity, reclassifying an instance and retiring a class are later steps.

## Contextual details

Whether a detail such as a cave number or an Assessor's deed gets a field, and on which class,
is the user's configuration decision. Such a value usually depends on the group, not only on
the member, so the UI should point out when it belongs on a membership class (the
[qualified-relation pattern](qualified-relation-event-pattern.md)) rather than on the member.
Until the user decides, the detail stays in the retained source as cited evidence.

## Identity per datasource

Each datasource has its own identity for an entity: a Wikidata QID, a Wikipedia page, a MANTO
record, a Perseus citation. These are kept as the instance's Sources. The instance has one
**internal identity** that joins them; references, curation, review choices, membership
decisions and object identity ⟨class, id⟩ use it, never a source's id.

The internal identity is kept stable by a **stored identity register**: each internal id is
created once with the set of source identities it joins, and every Build reuses it. Linking a
second source to an instance records a merge in the register, so nothing that references the
instance moves. Merges are explicit and require compatible classes (directive 9). *Not built
yet.*

Fields a datasource cannot serve for an instance (Wikidata-bound fields of a Wikipedia-only
entity) are reported as not applicable, distinct from examined-empty and from failure. Adding
fields for another datasource is the user's configuration, helped by the UI.

## Same labels

When instances in one view share a display label, ObjectView adds a short distinguishing
suffix only on the colliding captions, supplied by the instance through a contract method, so
ObjectView stays generic. *Agreed; may be revised once seen in use.*

## How a change is checked

`data/wikidata/egyptiangods/egyptiangods.membership.tsv` lists the exact typed members of every
Egyptian Gods group after loading the saved domain and its curation, guarded by
`EgyptianGodsMembershipIsCheckedInTest`. A population or curation change is accepted only when
its member-by-member difference is intended; counts alone are not enough.
