<script>
  let { user = $bindable('builder'), password = $bindable('') } = $props();
</script>

<div class="credentials">
  <label>Editor username <input required autocomplete="username" bind:value={user} /></label>
  <label>Editor password <input type="password" required autocomplete="current-password" bind:value={password} /></label>
</div>

<style>
  .credentials { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 180px), 1fr)); gap: 12px; }
  label { display: grid; gap: 4px; color: var(--muted); min-width: 0; }
  input { width: 100%; padding: 8px; border: 1px solid var(--line-strong); border-radius: var(--radius-sm); }
</style>
