<script>
  import { tick } from 'svelte';
  import { typeLabel } from './api.js';
  import ViewableChip from './ViewableChip.svelte';
  import Self from './ViewableCard.svelte';
  import ZoomableImage from './ZoomableImage.svelte';
  import LinkedText from './LinkedText.svelte';
  import SearchHighlight from './SearchHighlight.svelte';
  import { assetUrl } from './api.js';
  import { showSourceFields } from './sourceFieldVisibility.js';

  let { view, heading = false, depth = 0, ancestors = [], onNavigate = null,
    onWindowChange = null, onShowMap = null, mapOpening = false, dockVisible = true,
    fieldTab = $bindable(null), renderMap = null, searchPattern = null } = $props();
  const anchor = $props.id();
  const repeated = $derived(view.type && view.id
    ? ancestors.findLastIndex(item => item.type === view.type && item.id === view.id)
    : -1);
  const path = $derived([...ancestors, { type: view.type, id: view.id, anchor }]);
  const fields = $derived((view.fields ?? []).filter((field) => $showSourceFields || !field.sourceField));
  const fieldsByName = $derived(new Map(fields.map(field => [field.name, field])));
  const tabs = $derived((view.fieldTabs ?? []).map(tab => ({
    name: tab.name, fields: tab.fields.map(name => fieldsByName.get(name)).filter(Boolean)
  })).filter(tab => tab.fields.length));
  const activeTab = $derived(tabs.find(tab => tab.name === fieldTab) ?? tabs[0]);
  const activeFields = $derived(activeTab?.fields ?? fields);

  function moveTab(event, index) {
    let target;
    switch (event.key) {
      case 'ArrowLeft': target = (index + tabs.length - 1) % tabs.length; break;
      case 'ArrowRight': target = (index + 1) % tabs.length; break;
      case 'Home': target = 0; break;
      case 'End': target = tabs.length - 1; break;
      default: return;
    }
    event.preventDefault();
    fieldTab = tabs[target].name;
    event.currentTarget.parentElement.children[target]?.focus();
  }

  // A collection shows "fieldName (n)" like the desktop CollectionHeader convention.
  // The server sends its size; an object opened in place is not a collection.
  const fieldLabel = (f) => f.size == null ? (f.heading ?? f.name) : `${f.heading ?? f.name} (${f.size})`;

  // The server projects a singleton as a value. Counted collections take the
  // server's initial disclosure state and keep reader toggles per field name.
  let toggled = $state({});
  const folded = (f) => f.open === false && (f.name in toggled ? !toggled[f.name] : true);
  const foldable = (f) => f.open != null && (f.size ?? 0) > 0;
  const toggle = (f) => { toggled[f.name] = folded(f); };
  let entryChoices = $state({});
  const entryOpen = (field, entry, index) => entryChoices[field.name]?.[index] ?? entry.detailsOpen ?? false;
  const toggleEntry = (field, entry, index) => {
    const open = !entryOpen(field, entry, index);
    entryChoices[field.name] ??= {};
    entryChoices[field.name][index] = open;
  };

  let detached = $state(false);
  let windowPane = $state();
  let toWindow = $state();

  async function openWindow() {
    detached = true;
    onWindowChange(true);
    await tick();
    showWindow();
  }

  function showWindow() {
    if (windowPane.matches(':popover-open')) windowPane.hidePopover();
    windowPane.showPopover();
    windowPane.querySelector('button').focus({ preventScroll: true });
  }

  async function backToPanel() {
    windowPane.hidePopover();
    detached = false;
    await onWindowChange(false);
    await tick();
    toWindow?.focus({ preventScroll: true });
  }
</script>

{#if repeated >= 0}
  <ViewableChip ref={{ name: 'Already shown', ancestorDepth: ancestors.length - 1 - repeated }}
    {ancestors} {onNavigate} />
{:else}
{#if detached && dockVisible}
  <div class="card-dock">
    <span><SearchHighlight text={view.name} pattern={searchPattern} /></span>
    <button onclick={showWindow}>Show window</button>
  </div>
{/if}
<div bind:this={windowPane} popover={detached ? 'manual' : undefined}
    role={detached ? 'dialog' : undefined} aria-label={detached ? view.name : undefined}
    class:card-window={detached} hidden={!detached && !dockVisible}>
  {#if detached}
    <div class="window-bar">
      <button onclick={backToPanel}>Back to panel</button>
      <button onclick={backToPanel} aria-label="Close window" title="Close window">×</button>
    </div>
  {/if}
<div id={anchor} tabindex="-1" class="card" class:heading class:nested={depth > 0} class:deep={depth > 2}>
  {#if heading}
    <div class="title">
      <span class="name"><SearchHighlight text={view.name} pattern={searchPattern} /></span>
      <span class="badge">{typeLabel(view.type)}</span>
      {#if onWindowChange && !detached}
        <button class="to-window" bind:this={toWindow} onclick={openWindow}>To window</button>
      {/if}
    </div>
  {/if}

  {#if activeTab}
    <div class="field-tabs" role="tablist" aria-label="Card fields">
      {#each tabs as tab, index (tab.name)}
        <button id={`${anchor}-tab-${index}`} role="tab" aria-selected={tab === activeTab}
          aria-controls={`${anchor}-fields`} tabindex={tab === activeTab ? 0 : -1}
          onclick={() => fieldTab = tab.name} onkeydown={event => moveTab(event, index)}>{tab.name}</button>
      {/each}
    </div>
  {/if}
  <div id={`${anchor}-fields`} role={activeTab ? 'tabpanel' : undefined}
    aria-labelledby={activeTab ? `${anchor}-tab-${tabs.indexOf(activeTab)}` : undefined}>
  <dl class="fields">
    {#each activeFields as f (f.name)}
      {#if f.kind === 'map-drawing' && renderMap}
        <div class="map-field">
          <dt class="map-field-label">{fieldLabel(f)}</dt>
          <dd>{@render renderMap()}</dd>
        </div>
      {:else}
      <div class="field">
        <dt title={f.name}>
          {#if foldable(f)}
            <button class="fold" aria-expanded={!folded(f)} onclick={() => toggle(f)}>
              <span class="tri" class:open={!folded(f)}>▸</span>{fieldLabel(f)}
            </button>
          {:else}
            {fieldLabel(f)}
          {/if}
        </dt>
        <dd title={f.hoverText ?? undefined}>
          {#if folded(f) || f.kind === 'empty'}
            <!-- folded: name (size) alone; empty: the field name alone -->
          {:else if f.kind === 'map-action' && onShowMap}
            <button class="show-map" data-map-field={f.name} onclick={() => onShowMap(f.name)} disabled={mapOpening}>
              {mapOpening ? 'Opening map…' : 'Open map'}
            </button>
          {:else if f.kind === 'text'}
            {f.value}
          {:else if f.kind === 'linked-text'}
            <LinkedText parts={f.links} text={f.value} />
          {:else if f.kind === 'list'}
            <span class="chips">
              {#each f.values as v}<span class="tag">{v}</span>{/each}
            </span>
          {:else if f.kind === 'image'}
            <ZoomableImage src={assetUrl(f.url)} alt={f.name} maxWidth="100%" maxHeight="180px" />
          {:else if f.kind === 'images'}
            <div class="imgs">
              {#each f.values as u}
                <ZoomableImage src={assetUrl(u)} alt={f.name} maxWidth="160px" maxHeight="120px" />
              {/each}
            </div>
          {:else if f.kind === 'link'}
            <a href={f.url} target="_blank" rel="noreferrer">{f.label} ↗</a>
          {:else if f.kind === 'ref'}
            <ViewableChip ref={f.ref} depth={depth + 1} ancestors={path} {onNavigate} />
          {:else if f.kind === 'refs'}
            <div class="refs">
              {#each f.refs as r}<ViewableChip ref={r} depth={depth + 1} ancestors={path} {onNavigate} />{/each}
            </div>
          {:else if f.kind === 'map'}
            <div class="refs">
              {#each f.entries as entry, index}
                <div>
                  {#if entry.key && entry.details}
                    <button class="fold" aria-expanded={entryOpen(f, entry, index)}
                      aria-label={`Details for ${entry.key.name}`}
                      onclick={() => toggleEntry(f, entry, index)}>
                      <span class="tri" class:open={entryOpen(f, entry, index)}>▸</span>
                    </button>
                  {/if}
                  {#if entry.key}<ViewableChip ref={entry.key} depth={depth + 1} ancestors={path} {onNavigate} />{/if}
                  {#if entry.details && (!entry.key || entryOpen(f, entry, index))}
                    <Self view={entry.details} depth={depth + 1} ancestors={path} {onNavigate} />
                  {/if}
                </div>
              {/each}
            </div>
          {:else if f.kind === 'inline'}
            <div class="inline">
              {#each f.nodes as n}<Self view={n} heading={Boolean(n.name)} depth={depth + 1} ancestors={path} {onNavigate} />{/each}
            </div>
          {/if}
        </dd>
      </div>
      {/if}
    {/each}
  </dl>
  </div>
</div>
</div>
{/if}

<style>
  .card.heading {
    background: var(--panel);
    border: 1px solid var(--line);
    border-radius: var(--radius);
    box-shadow: var(--shadow);
    padding: 16px 18px;
  }

  .title {
    display: flex;
    align-items: baseline;
    flex-wrap: wrap;
    gap: 6px 10px;
    margin-bottom: 12px;
    padding-bottom: 12px;
    border-bottom: 1px solid var(--line);
  }
  .title .name {
    font-size: 1.15rem;
    font-weight: 650;
    letter-spacing: -0.01em;
    overflow-wrap: anywhere;
  }

  .to-window { margin-inline-start: auto; }
  .show-map { color: var(--accent); }
  .card-dock, .window-bar {
    display: flex;
    align-items: center;
    gap: 8px;
    padding: 8px 12px;
    background: var(--panel);
  }
  .card-dock {
    justify-content: space-between;
    border: 1px solid var(--line);
    border-radius: var(--radius);
  }
  .card-window {
    position: fixed;
    inset: max(72px, 10dvh) 3vw auto auto;
    box-sizing: border-box;
    width: min(760px, 94vw);
    max-height: calc(90dvh - 74px);
    margin: 0;
    padding: 0;
    overflow: auto;
    color: var(--fg);
    background: var(--panel);
    border: 1px solid var(--line-strong);
    border-radius: var(--radius);
    box-shadow: var(--shadow);
  }
  .card-window .card { border: 0; box-shadow: none; }
  .window-bar {
    position: sticky;
    top: 0;
    z-index: 1;
    justify-content: end;
    border-bottom: 1px solid var(--line);
  }

  /* Query on the card's OWN width so deeply-nested cards collapse the two-column
     field grid — otherwise a depth-3 card squeezes the value column to a few px and
     names wrap one character per line. */
  .fields { margin: 0; display: flex; flex-direction: column; }
  .field-tabs { display: flex; flex-wrap: wrap; gap: 4px; margin-block: 10px; }
  .field-tabs button { padding: 5px 9px; border: 1px solid var(--line); border-radius: var(--radius-sm); }
  .field-tabs [aria-selected="true"] { color: var(--accent); background: var(--accent-weak); border-color: var(--accent); }
  .map-field dd { margin: 0; }
  .map-field-label { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
  .field {
    display: grid;
    /* minmax floors keep the value column from collapsing to a few px. */
    grid-template-columns: minmax(0, 132px) minmax(0, 1fr);
    gap: 14px;
    padding: 6px 0;
    align-items: start;
  }

  /* A nested card ("section") stacks label-over-value so the value gets the full row,
     and compacts progressively as it deepens. */
  .card.nested .field { grid-template-columns: 1fr; gap: 2px; }
  .card.nested .field dt { font-weight: 600; }
  .card.nested.heading { padding: 10px 12px; box-shadow: none; }
  .card.deep.heading { padding: 6px 8px; border-radius: var(--radius-sm); }
  .field + .field { border-top: 1px solid #f2f3f6; }
  dt { color: var(--muted); font-size: 0.86rem; padding-top: 1px; overflow-wrap: anywhere; }
  dd { margin: 0; min-width: 0; overflow-wrap: anywhere; }

  .chips, .refs { display: flex; flex-wrap: wrap; gap: 6px; }
  .tag {
    background: var(--chip-bg);
    border: 1px solid var(--line);
    border-radius: 6px;
    padding: 1px 8px;
    font-size: 0.86rem;
  }
  .inline { display: grid; gap: 10px; }
  .fold {
    display: inline-flex;
    align-items: baseline;
    gap: 4px;
    padding: 0;
    background: none;
    color: inherit;
    font: inherit;
    text-align: left;
  }
  .fold .tri { color: var(--faint); font-size: 0.7em; transition: transform 0.12s ease; }
  .fold .tri.open { transform: rotate(90deg); color: var(--muted); }
  .imgs { display: flex; flex-wrap: wrap; gap: 8px; }

  @media (max-width: 720px) {
    .card.heading { padding: 12px 14px; }
    .field { grid-template-columns: 1fr; gap: 2px; padding: 7px 0; }
    dt { font-weight: 600; }
  }
</style>
