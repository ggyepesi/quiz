<script>
  import { onMount } from 'svelte';
  import Self from './FieldPicker.svelte';
  import { getFields } from '$lib/api.js';

  let {
    type, initialFields = null, path = '', depth = 0, label,
    selected, onToggle, canSelect = () => true, canExpand = () => true,
    limits = {}, onLimit = null
  } = $props();

  let fields = $state([]);
  let loading = $state(true);
  let failed = $state(false);
  let open = $state({});

  onMount(async () => {
    try {
      fields = initialFields ?? (await getFields(type, path)) ?? [];
    } catch {
      failed = true;
    } finally {
      loading = false;
    }
  });
</script>

{#if loading}
  <p class="status" role="status">Loading fields…</p>
{:else if failed}
  <p class="status" role="alert">Could not load these fields.</p>
{:else}
  {#each fields as field (field.name)}
    {@const fieldPath = path ? `${path}.${field.name}` : field.name}
    {@const name = field.label ?? field.name}
    {@const selectable = canSelect(field, fieldPath, depth)}
    {@const expandable = field.expandable && canExpand(field, fieldPath, depth)}
    {@const ticked = selected.includes(fieldPath) || selected.some((choice) => choice.startsWith(`${fieldPath}.`))}
    {#if selectable || expandable}
      <div class="field" style:padding-left={`${depth * 14}px`}>
        {#if expandable}
          <button type="button" class="expand" aria-label={`Expand ${name}`} aria-expanded={!!open[fieldPath]}
            onclick={() => (open = { ...open, [fieldPath]: !open[fieldPath] })}>{open[fieldPath] ? '▾' : '▸'}</button>
        {:else}
          <span class="expand"></span>
        {/if}
        <label>
          {#if selectable}
            <input type="checkbox" aria-label={`${label} field ${name}`} checked={ticked}
              onchange={(event) => onToggle(fieldPath, event.currentTarget.checked)} />
          {/if}
          <span>{name}</span>
        </label>
        {#if onLimit && field.collection && selected.includes(fieldPath)
          && !selected.some((choice) => choice.startsWith(`${fieldPath}.`))}
          <label class="item-limit">
            <span>Max items</span>
            <input type="number" min="1" step="1" placeholder="All" aria-label={`Max items for ${fieldPath}`}
              value={limits[fieldPath] ?? ''}
              oninput={(event) => onLimit(fieldPath, event.currentTarget.valueAsNumber)} />
          </label>
        {/if}
      </div>
      {#if expandable && open[fieldPath]}
        <Self {type} path={fieldPath} depth={depth + 1} {label} {selected} {onToggle} {canSelect} {canExpand}
          {limits} {onLimit} />
      {/if}
    {/if}
  {/each}
{/if}

<style>
  .field { display: flex; align-items: center; gap: 5px; min-height: 28px; }
  .field label { display: flex; align-items: center; gap: 7px; min-width: 0; cursor: pointer; }
  .field span { overflow-wrap: anywhere; }
  .field .item-limit { margin-left: auto; font-size: 0.8rem; cursor: default; }
  .item-limit input { width: 4.5rem; }
  .expand { width: 20px; flex: none; padding: 0; color: var(--muted); }
  button.expand:hover { color: var(--accent); }
  .status { padding-left: 24px; color: var(--muted); }
</style>
