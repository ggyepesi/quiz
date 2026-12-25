<script>
  let { reveal, advance, advanceLabel, hint = null, revealLabel = 'Show answer', children } = $props();
</script>

<div class="actions">
  {@render children?.()}
  {#if hint}<button onclick={hint}>Hint</button>{/if}
  {#if reveal}
    <button onclick={reveal}>{revealLabel}</button>
  {/if}
  {#if advance}
    <button class="primary" onclick={advance}>{advanceLabel}</button>
  {/if}
</div>

<style>
  .actions { display: flex; flex-wrap: wrap; justify-content: center; gap: 8px; margin: 16px 0 0; }
  button { padding: 9px 13px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
  .primary { background: var(--accent); color: white; font-weight: 600; }
</style>
