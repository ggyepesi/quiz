<script>
  let { message, actions } = $props();
</script>

<div class="problem">
  <p role="alert">{message}</p>
  <div class="actions">
    {#each actions as action (action.label)}
      <button type="button" onclick={action.run}>{action.label}</button>
    {/each}
  </div>
</div>

<style>
  .problem { margin-block: 10px; padding: 10px; border: 1px solid var(--line); border-radius: var(--radius-sm); }
  p { color: #b00020; margin: 0 0 8px; overflow-wrap: anywhere; }
  .actions { display: flex; flex-wrap: wrap; gap: 6px; justify-content: center; }
  button { padding: 6px 9px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
</style>
