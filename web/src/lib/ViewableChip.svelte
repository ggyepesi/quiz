<script>
  import { getViewable, assetUrl } from './api.js';
  import ViewableCard from './ViewableCard.svelte';
  import LinkedText from './LinkedText.svelte';

  let { ref, depth = 0 } = $props();

  let open = $state(false);
  let loading = $state(false);
  let child = $state(null);
  let missing = $state(false);

  async function toggle() {
    open = !open;
    if (open && !child && !loading) {
      if (ref.inline) {
        child = ref.inline;   // a value object — contents embedded, no fetch
      } else {
        loading = true;
        try {
          child = await getViewable(ref.type, ref.id, ref.via, () => { missing = true; });
        } catch {
          child = null;
        } finally {
          loading = false;
        }
      }
    }
  }
</script>

<!-- With neither an id to fetch nor embedded content, nothing is ticked below the
     caption: the chip is the caption alone and does not open. -->
{#if missing}
<span class="chip plain" role="status">{ref.name} (not available)</span>
{:else if !ref.id && !ref.inline}
<span class="chip plain">
  {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
  {#if ref.links?.length}
    <span class="name" title={ref.name}><LinkedText parts={ref.links} text={ref.name} /></span>
  {:else if ref.url}
    <a class="name" href={ref.url} target="_blank" rel="noreferrer" title={ref.name}>{ref.name} ↗</a>
  {:else}
    <span class="name" title={ref.name}>{ref.name}</span>
  {/if}
</span>
{:else}
<div class="chip" class:open>
  {#if ref.links?.length || ref.url}
    <div class="head linked-head">
      <button class="disclosure" onclick={toggle} aria-label={open ? 'collapse' : 'expand'}>
        <span class="tri" class:open>▸</span>
      </button>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name" title={ref.name}>
        {#if ref.links?.length}
          <LinkedText parts={ref.links} text={ref.name} onPlain={toggle} />
        {:else}
          <a href={ref.url} target="_blank" rel="noreferrer">{ref.name} ↗</a>
        {/if}
      </span>
    </div>
  {:else}
    <button class="head" onclick={toggle}>
      <span class="tri" class:open>▸</span>
      {#if ref.thumb}<img class="avatar" src={assetUrl(ref.thumb)} alt="" loading="lazy" />{/if}
      <span class="name" title={ref.name}>{ref.name}</span>
    </button>
  {/if}

  {#if open}
    <div class="body">
      {#if loading}
        <span class="hint">Loading…</span>
      {:else if child}
        <ViewableCard view={child} depth={depth} />
      {:else}
        <span class="hint">Could not load the card</span>
      {/if}
    </div>
  {/if}
</div>
{/if}

<style>
  .chip { display: inline-block; max-width: 100%; }
  .chip.plain {
    display: inline-flex;
    align-items: baseline;
    gap: 5px;
    padding: 2px 9px;
    border-radius: 12px;
    background: var(--chip-bg);
  }
  .chip.open { display: block; }

  .head {
    display: inline-flex;
    align-items: baseline;
    gap: 5px;
    max-width: 100%;
    text-align: left;
    padding: 2px 9px 2px 6px;
    border-radius: 12px;
    background: var(--chip-bg);
    color: var(--accent);
    font-weight: 500;
  }
  .head:hover { background: var(--chip-hover); }
  .linked-head:hover { background: var(--chip-hover); }
  .disclosure {
    display: inline-flex;
    padding: 0;
    border: 0;
    background: none;
    color: inherit;
    font: inherit;
  }

  .tri {
    color: var(--faint);
    font-size: 0.7em;
    transition: transform 0.12s ease;
    flex: none;
  }
  .tri.open { transform: rotate(90deg); color: var(--muted); }

  .avatar {
    flex: none;
    width: 20px;
    height: 20px;
    border-radius: 50%;
    object-fit: cover;
    align-self: center;
    background: var(--chip-hover);
  }

  /* Wrap at word boundaries, not mid-word — a long name like "Emil von Behring" breaks
     at spaces, never one char per line (full name in the title tooltip). */
  .name { overflow-wrap: break-word; word-break: normal; }

  .body {
    margin: 6px 0 8px 9px;
    padding-left: 12px;
    border-left: 2px solid var(--line-strong);
  }
  .hint { color: var(--faint); font-style: italic; }
</style>
