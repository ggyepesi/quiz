<script>
  import { onMount } from 'svelte';
  import Self from './FieldPicker.svelte';
  import { getFields } from '$lib/api.js';

  // promptFields/answerFields are arrays of dotted paths (e.g. "namedAfter.area").
  // onPrompt/onAnswer(path, checked) toggle membership in those arrays.
  let {
    type,
    initialFields = null,
    path = '',
    promptFields,
    answerFields,
    onPrompt,
    onAnswer,
    hintField = '',
    onHint = null,
    depth = 0,
    connectionMode = false,
    // Field paths to hide — the dimension(s) the current quiz group is scoped by are
    // constant across its members, so they'd be a degenerate prompt / giveaway answer.
    exclude = new Set()
  } = $props();

  let fields = $state([]);
  let loading = $state(true);
  let open = $state({}); // full path -> expanded?

  onMount(async () => {
    fields = initialFields ?? (await getFields(type, path)) ?? [];
    loading = false;
  });

  const full = (name) => (path ? `${path}.${name}` : name);
  const leftLabel = $derived(connectionMode ? 'Card' : 'Query');
  const rightLabel = $derived(connectionMode ? 'Connection' : 'Answer');
  const cardField = (fieldPath) => !connectionMode || !answerFields.some(
    (connection) => fieldPath === connection || fieldPath.startsWith(`${connection}.`));
  const canHint = (fieldPath) => ![...promptFields, ...answerFields].some(
    (used) => used === fieldPath || used.startsWith(`${fieldPath}.`) || fieldPath.startsWith(`${used}.`));

</script>

{#if depth === 0}
  <div class="fhead">
    <span class="fname">Field</span><span class="cb">{leftLabel}</span><span class="cb">{rightLabel}</span>
    {#if onHint}<span class="cb">Hint</span>{/if}
  </div>
{/if}

{#if loading}
  <div class="hint" style="padding-left:{depth * 14 + 18}px">Loading…</div>
{:else}
  {#each fields as f}
    {@const fp = full(f.name)}
    {#if !exclude.has(fp)}
    <div class="frow">
      <span class="fname" style="padding-left:{depth * 14}px">
        {#if f.expandable && cardField(fp)}
          <button class="exp" onclick={() => (open = { ...open, [fp]: !open[fp] })} aria-label="expand">{open[fp] ? '▾' : '▸'}</button>
        {:else}
          <span class="exp"></span>
        {/if}
        <span class="nm" title={f.name}>{f.label ?? f.name}</span> <span class="kind">{f.kind}</span>
      </span>
      <span class="cb">
        {#if cardField(fp)}
          <input type="checkbox" aria-label={`${leftLabel} field ${f.label ?? f.name}`}
            checked={promptFields.includes(fp)} onchange={(e) => onPrompt(fp, e.currentTarget.checked)} />
        {/if}
      </span>
      <span class="cb">
        {#if !connectionMode || (depth === 0 && f.connection)}
          <input type="checkbox" aria-label={`${rightLabel} field ${f.label ?? f.name}`}
            checked={answerFields.includes(fp)} onchange={(e) => onAnswer(fp, e.currentTarget.checked)} />
        {/if}
      </span>
      {#if onHint}
        <span class="cb">
          {#if canHint(fp)}
            <input type="checkbox" aria-label={`Hint field ${f.label ?? f.name}`} checked={hintField === fp}
              onchange={(e) => onHint(e.currentTarget.checked ? fp : '')} />
          {/if}
        </span>
      {/if}
    </div>
    {#if f.expandable && open[fp] && cardField(fp)}
      <Self {type} path={fp} {promptFields} {answerFields} {onPrompt} {onAnswer} {hintField} {onHint} {exclude} {connectionMode} depth={depth + 1} />
    {/if}
    {/if}
  {/each}
{/if}

<style>
  .fhead,
  .frow {
    display: flex;
    align-items: center;
    gap: 4px;
  }
  .fhead {
    font-size: 0.76rem;
    color: var(--muted);
    padding: 2px 0 4px;
    border-bottom: 1px solid var(--line);
    margin-bottom: 2px;
  }
  .frow {
    padding: 2px 0;
  }
  .fname {
    flex: 1;
    min-width: 0;
    display: flex;
    align-items: center;
    gap: 4px;
    overflow: hidden;
  }
  .nm {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .cb {
    width: 64px;
    flex: none;
    display: flex;
    justify-content: center;
  }
  .exp {
    width: 16px;
    flex: none;
    color: var(--faint);
    font-size: 0.72em;
    background: none;
    border: none;
    cursor: pointer;
    padding: 0;
  }
  .exp:hover {
    color: var(--accent);
  }
  .kind {
    color: var(--faint);
    font-size: 0.8em;
    flex: none;
  }
  .hint {
    color: var(--muted);
    font-style: italic;
    font-size: 0.85em;
    padding: 3px 0;
  }
</style>
