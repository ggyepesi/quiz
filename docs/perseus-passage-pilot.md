# Perseus passage pilot: Apollodorus, *Library* 2.5

The **Mythology** domain declares one Perseus text source for the *Library*
(Wikidata **Q817383**). It uses the English translation by J. G. Frazer (1921),
in the [Perseus Digital Library TEI edition](https://github.com/PerseusDL/canonical-greekLit/blob/master/data/tlg0548/tlg001/tlg0548.tlg001.perseus-eng2.xml),
credited to the Perseus Digital Library, Tufts University under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). The pilot is
bounded to the CTS chapter `urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5`.
[Theoi's Book 2](https://www.theoi.com/Text/Apollodorus2.html) is a reference for
comparison only; no application request, passage text or link decision uses it.

The field uses the shared **Configured text sources → Text passages as
instances** operation, also used by the Norse *Prose Edda*. The text-source
declaration chooses how to read each edition (Perseus TEI or MediaWiki);
the review recipe only maps passages to fields. Perseus uses the edition’s
numbered sections; there is no division setting to save. Build lists the recipe and its
document under **Not run by Build (Find data review)**.

## Run a review

1. Open **Mythology** in Unified Workbench. If your snapshot predates the pilot,
   load the existing characters with **Build → Project → Load instances** if they
   are not already loaded. Select **ClassicalWork**, then choose **Build → Project →
   Run a single step → Generate class to add**. Click **Execute**, then **Add to loaded
   instances**. This adds *Library* (Q817383) in memory without regenerating the
   characters or running `DeityGroupDiscovery`. Use **Save domain** if you want the
   new work to remain available after reopening the project.
2. Pick `ClassicalWork.passages` in the configuration tree.
   Open **Datasource → Selected field → Configured field evidence → Text passages**
   and click **Find text passages…**.
3. Review the 12 proposed `ClassicalPassage` records individually. Each keeps the
   section’s full CTS citation, a reader link (for example,
   [2.5.5, the Augean stables](https://scaife.perseus.org/reader/urn:cts:greekLit:tlg0548.tlg001.perseus-eng2:2.5.5/)),
   and the fetched edition’s content digest. The prose excludes editorial
   footnotes. The shared Norse matcher suggests references only to loaded
   `Character` instances by unique label or alias; a name match is not a claim
   of participation, and ambiguous names remain unlinked.
4. Use **Stage selected** for the cards you want to keep. This is the same
   curation workflow as for the Norse texts. The pilot does not generate new
   character identities, change existing `Episode` instances, or change the
   Build steps.

## Limits of the pilot

- **The edition is not pinned.** The client reads the TEI file from the
  `master` branch of `PerseusDL/canonical-greekLit` on GitHub. No revision is
  recorded, only the SHA-256 digest of the whole file, so an upstream commit
  changes the digest on every passage of that work. A passage's identity is its
  CTS citation, not the digest, so already-accepted passages are not proposed again.
- **Each chapter reads the whole edition file.** A text source naming several
  chapters of the same work fetches that file once per chapter. The pilot names
  one chapter; batching or retaining the file is needed before it names many.
