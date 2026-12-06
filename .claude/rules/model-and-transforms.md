---
description: Declared roles, carrier shapes, identity, and the order a generation must run in
paths:
  - "app/src/main/java/domain/config/**/*.java"
  - "app/src/main/java/domain/compile/**/*.java"
  - "app/src/main/java/domain/build/**/*.java"
  - "app/src/main/java/domain/runtime/**/*.java"
  - "app/src/main/java/domain/transform/**/*.java"
  - "objectview/src/main/java/objectview/field/**/*.java"
---

# No name-based special-casing

**No code may special-case a field or class by its literal NAME** (`"qid"`, `"name"`, `"id"`,
`"source"`, `"record"`, …). Any special role — identity, display title, provenance, link,
entity-vs-value — is declared EXPLICITLY and read through a generic public mechanism: an
annotation, a contract method, or a declaration API for dynamic objects.

Name inference has bitten this project repeatedly (Oscar fields, then the provenance `source`
field, whose `@Link` field was named `qid` and so was treated as a Wikidata entity — a phantom
`source.qid` path, coverage reading 0.0, one object showing three different sub-field names).
Renaming only moved the collision. The bug class disappears only when no layer keys on names.

Identity and display come from the `Viewable` contract (`getIdentifier()` / `getDisplayName()`),
never from a field called `qid` or `name`. `NameBasedRoleGuardTest` fails on new violations;
add to its allowlist only together with a declared-role replacement.

# Carriers are siblings, never subclasses

**No `XDynamicObject extends YDynamicObject`.** A statement carrier must not extend the entity
carrier — it would inherit qid/entity identity semantics a statement does not have. Entities
identify by QID, statements by GUID plus property: different *shapes*, not a specialization.

Carriers are siblings over a neutral, source-agnostic base, each composing its own identity
shape. Provenance is a **field descriptor** on the carrier (`X.source : WikidataViewable`),
swappable to re-anchor X — not an inherited base class.

# Identity

Object identity is ⟨typeKey, id⟩, not name — that is what stops a State and a Group both called
"France" from merging, and it acts at SAVE time. A VALUE object has no id and is inlined; an
ENTITY has an id, is pooled and referenced. `@Inline` is the explicit opt-in.

An accepted instance exposes its saved record as the stable **Accepted source** provenance
field. The provider name, record name and exact recorded URL are values, not class-field keys.
The curation sidecar owns the record; the instance projects it without copying it into the
generated snapshot or replacing the registered providers' configured identity/source fields.

# Admission is not representation

An evidence rule such as `Person: P31 = Q5` declares non-exclusive membership admission. It
must never globally choose the carrier used by a consuming role. That choice is an explicit,
ordered contextual representation on the role (`Laureate -> Person`); importing or inspecting
an admission alone performs no retyping. See `docs/contextual-entity-representation.md`.
An authored subclass inherits its base's admission, including across a model import; it does
not duplicate that declaration merely to participate in contextual representation.

This is the single pattern for a base whose members may have several typed extensions.
Known extensions may be produced directly; inheritance makes them base instances without
running a base query. Unspecialized candidates may instead enter through a field
(`laureates -> Laureate`) or the base's own source membership (`item P31 type`), after
which ordered contextual representations choose admitted extensions and leave the base as
the fallback. It applies equally to an independently populated source class, a statement
participant such as `Laureate`, and an owned class's derived `owner` reference. `Viewable`
is an ObjectView implementation contract, never a semantic target class shown or stored by
ModelBuilder.

# Statement triple ownership

A Statement class owns its source triple. Its property and subject/object population bounds
are configured on that triple. Its fields explicitly declare `Statement subject` or
`Statement object` to say where those ends are stored; they do not repeat the property.
An acquiring domain must declare destinations for both ends: either missing end is a validation
error because it produces an incomplete reified record. A reusable model may leave an end open,
but validation reports it as a warning. Legacy fields that repeat the statement property migrate
only when exactly one candidate exists; ambiguity is reported and never guessed.

The class named by an ENTITY statement field describes the stored value's representation. Its
membership, seeds, and field-level allowed values must never silently become a statement-end
bound. Graph-frontier anchors and accepted frontier additions likewise belong to the statement
triple's object bound, not to the represented class's seeds.

# Generation order

The pipeline's order encodes real dependencies. Changing it means checking these:

1. Load the declared fields of role members **first** — that evidence is what classification
   reads, and re-fetching it is a second download of the same claims.
2. Classify entity kinds from stored evidence, then fetch remotely only for candidates that had
   **no** stored evidence.
3. Build owned components **after** kinds are settled: a Nominee must already BE a Person before
   `Person.structuredName` can be produced for it.
4. Run a second field-load pass for what the new kinds and parts declare, skipping declarations
   the first pass covered — by exact covered QIDs, never by count, because a count cannot see
   one entity replace another.
5. Canonicalize and prune dead stubs **after** acquisition, so "not fetched yet" is never
   mistaken for "dead".
6. After acquisition, an owned part survives only when one of its configured fields other than
   the derived owner reference is populated: the part is made before acquisition so its fields
   have somewhere to load, so the owner link alone is construction context, not content. A
   reference to another owned part counts only when that part survives, so empty chains and
   cycles disappear together, and removing a part also clears the field that produced it
   (`OwnedComponents.pruneValuelessParts`). Source entities are not subject to this, since their
   source identity and admission are evidence of existence, and statements keep their stricter
   declared-end rule. `ConstructedInstanceContent` states the rule generally; another constructed
   kind joins it only when something forces it.
7. An inverse returns the instance whose configured forward field or path is read. An inverse
   of a field on an owned part returns that part. An explicitly chosen path through an owned
   field, such as `Mammal.discovery.discoverers`, returns the producing Mammal. Both link to
   already typed members of the current pool. After pruning, refresh these inverses and replay
   the dependent unions and projections against the surviving parts.

An owned class is produced per owning instance on the OWNER's QID; being owned is a property of
the CLASS, where it is produced is a property of the FIELD (the production site is part of the
type key). A part is never a served type. Unless its class has an explicit canonical naming rule,
its display name follows its owner. The class/field context says which component it is; that
implementation distinction is not appended to the instance name. Every part also carries the
same visibly declared, derived, read-only singular `owner` reference. Its value is the actual
producing instance. The reference uses the same named role plus contextual-representation
construct as every other polymorphic entity field, so different production sites may supply
different admitted owner representations without a second unclassed-entity mechanism.
The reference is recognised by its stored `OWNER_REFERENCE` production kind, never by the name
`owner`; an authored field under that name is left untouched and reported as a collision.
The named owner role is authored model vocabulary. Deriving an owned class's read-only
`owner` target may select that role, but load, save, import and validation never create or
delete the role; a missing required role is reported as a model error.
An owned field source at a production site may read a qualifier of the owner's configured
Wikidata property. Its fields read the first valued statement at the selected rank so a
single component keeps related qualifiers together. A local production site may edit its
source override while the imported component's shared declaration stays read-only.

Remap re-runs the pure transforms offline in the same order. Enrich is additive and works in
place, checkpointed by exact covered QIDs.

A collection assembled from several already-produced routes is one `UNION` field production.
It stores ordered field paths on the field, picked from the owning class's declared fields with
the finite field picker (never typed), runs after inverts in the shared replayable transform
sequence, leaves its source fields intact, and deduplicates by normal value identity. It records
no per-value provenance. A union may read another union in any declaration order: the step repeats
until no union changes. It is never compiled into a datasource query and never reimplements
acquisition for one domain.

Class hierarchy groups are a read-only projection, never another saved group tree. Declared
base-class edges are authoritative. Among classes declared under the same branch, a non-empty
class may be shown below the smallest strict containing class when every current member also
satisfies that containing class's membership; equal and empty populations are not hierarchy
evidence. This is the same strict-member-containment decision used by the ordinary group
outline, not a class-only approximation. ModelBuilder, TransformApp and served domains obtain
the class projection from the same builder.

A non-empty group projects the ordinary fields shared by all its current members. Scalar and
reference fields require one identical known value on every member; collection fields project
their intersection. Missing values are not agreement. The projected values are not stored on
the group: membership changes recompute them. Relations need no separate rule because they are
entity-valued fields.

# Wikipedia category relations

A field's one Wikipedia-category source may interpret retained direct category memberships
in two authored ways: an optional title pattern containing exactly one `<value>`, and any
number of exact `category → Wikidata value QID` mappings. They are additive; an exact mapping
wins for its category. Several exact categories may deliberately name the same value, so
maintained groups such as “Cat gods” and “Cat goddesses” need no title heuristic.

This rule never crawls the category tree, invents a value from the field name, or imports every
member of a broad category. Generation retains the categories on the already-bounded entities'
linked English Wikipedia pages; review interprets only those memberships. ModelBuilder and
Transform use the same complete editor and the same source-recipe codec.

# SPARQL

Compose Wikidata SPARQL with `wikidata.query.WikidataQueryBuilder`. Extend the shared builder when
a query needs a missing construct. When migrating an existing query, test that the builder produces
the exact same text for each supported query shape.

Generated queries follow `docs/sparql-generation-rules.md` (R1–R18): two-sided VALUES, a
membership backbone, grouped SAMPLE/GROUP_CONCAT with inline labels instead of a flat LIMIT, and
awareness that WDQS can answer a partial result as a silent 200. A query that drifts in count
between runs is usually violating one of them.
