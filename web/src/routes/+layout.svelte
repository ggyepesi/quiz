<script>
  import '../app.css';
  import SiteNav from '$lib/SiteNav.svelte';
  let { children } = $props();
</script>

<div class="shell">
  <SiteNav />
  <div class="page-body">{@render children()}</div>
</div>

<style>
  .shell { display: flex; flex-direction: column; height: 100vh; }
  .page-body { flex: 1; min-height: 0; overflow-y: auto; }
</style>
