package graphview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.application.Platform;
import javafx.embed.swing.JFXPanel;
import javafx.scene.Scene;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import netscape.javascript.JSObject;
import objectview.utils.BrowserLauncher;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/** Swing host for a local Cytoscape.js graph. No provider or domain knowledge lives here. */
public final class InteractiveGraphView extends JPanel implements AutoCloseable {
    private enum LayoutChoice {
        HIERARCHY("Hierarchy", "hierarchy"),
        RADIAL_HIERARCHY("Radial hierarchy", "radial"),
        CIRCLE("Circle", "circle"),
        CONCENTRIC_DEPTH("Concentric by depth", "concentric"),
        GRID("Grid", "grid"),
        FORCE_DIRECTED("Force-directed", "cose"),
        RANDOM("Random", "random");

        private final String label;
        private final String scriptName;
        LayoutChoice(String label, String scriptName) {
            this.label = label;
            this.scriptName = scriptName;
        }
        @Override public String toString() { return label; }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CYTOSCAPE = "/META-INF/resources/webjars/cytoscape/3.33.1/dist/cytoscape.min.js";
    private static final String HTML_LABEL = "/META-INF/resources/webjars/cytoscape-node-html-label/1.2.2/dist/cytoscape-node-html-label.min.js";

    /** The classpath assets this renderer needs, so a version bump fails at build. */
    static java.util.List<String> assetPaths() {
        return java.util.List.of(CYTOSCAPE, HTML_LABEL);
    }
    private final JPanel host = new JPanel(new BorderLayout());
    private final JLabel status = new JLabel("Run discovery to draw the graph.");
    private final boolean diagram;
    // Written on the EDT, read on the FX thread — by the load handler that sends the
    // first graph, and by the bridge resolving a clicked node's link. A stale read here
    // would look like a node on screen having no link, intermittently.
    private volatile GraphViewModel model = new GraphViewModel(List.of(), List.of());
    private Consumer<Set<String>> selectionListener = ignored -> { };
    private Consumer<String> activationListener = ignored -> { };
    private Consumer<String> disclosureListener = ignored -> { };
    private volatile WebEngine engine;
    // WebEngine stores Java members weakly. Retain the bridge for as long as the
    // page can call it; otherwise buttons keep running JavaScript but their Java
    // destination can disappear after an unrelated garbage collection.
    private volatile Bridge bridge;
    private boolean initialized;
    private volatile boolean closed;

    public InteractiveGraphView() {
        this(false);
    }

    /** A diagram with labels only. Activating a node or edge asks the host to show its details. */
    public static InteractiveGraphView diagram() {
        return new InteractiveGraphView(true);
    }

    private InteractiveGraphView(boolean diagram) {
        super(new BorderLayout());
        this.diagram = diagram;
        JToolBar tools = new JToolBar();
        tools.setFloatable(false);
        tools.add(button("Fit", "fitGraph()"));
        tools.add(button("Zoom in", "zoomGraph(1.25)"));
        tools.add(button("Zoom out", "zoomGraph(0.8)"));
        tools.addSeparator();
        tools.add(new JLabel("Layout:"));
        JComboBox<LayoutChoice> layouts = new JComboBox<>(LayoutChoice.values());
        layouts.setSelectedItem(LayoutChoice.HIERARCHY);
        layouts.setToolTipText("Try the same discovered graph with a different Cytoscape layout");
        tools.add(layouts);
        JButton applyLayout = new JButton("Apply layout");
        applyLayout.addActionListener(event -> {
            LayoutChoice selected = (LayoutChoice) layouts.getSelectedItem();
            if (selected != null) runScript("layoutGraph('" + selected.scriptName + "')");
        });
        tools.add(applyLayout);
        tools.addSeparator();
        tools.add(button("Collapse selected", "collapseSelected()"));
        tools.add(button("Expand selected", "expandSelected()"));
        tools.add(button("Open selected link", "openSelected()"));
        JLabel help = new JLabel("  ⓘ  ");
        help.setToolTipText("<html><b>Graph controls</b><br>Click a node to select it<br>Cmd/Ctrl-click to extend selection<br>Drag nodes or the canvas<br>Scroll or use Zoom to change scale<br>Right-click a node to fold/unfold descendants<br>Click the QID link to open the source</html>");
        tools.add(help);
        tools.addSeparator();
        tools.add(status);
        if (!diagram) add(tools, BorderLayout.NORTH);
        add(host, BorderLayout.CENTER);
        // A tab can become visible without changing the WebView's dimensions.
        // The page handles size changes after WebKit has laid out its viewport.
        addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override public void componentShown(java.awt.event.ComponentEvent event) {
                refresh();
            }
        });
    }

    @Override public void addNotify() {
        super.addNotify();
        if (!initialized) {
            initialized = true;
            JFXPanel fxHost = new JFXPanel();
            host.add(fxHost, BorderLayout.CENTER);
            host.revalidate();
            Platform.runLater(() -> {
                // JavaFX is a shared renderer embedded in Swing, not the owner of the
                // application lifecycle. If its last JFXPanel disappears, implicit exit
                // terminates QuantumRenderer; a later WebKit image disposal or a newly
                // opened graph then submits work to that terminated pool.
                Platform.setImplicitExit(false);
                if (!closed) initializeFx(fxHost);
            });
        }
    }

    public void model(GraphViewModel value) {
        setModel(value, "reset");
    }

    /** Show a focused graph and remember the outgoing viewport for the return. */
    public void pushModel(GraphViewModel value) {
        setModel(value, "push");
    }

    /** Return the given number of pushes and restore the viewport remembered by the earliest. */
    public void popModel(GraphViewModel value, int levels) {
        setModel(value, "pop", Math.max(1, levels));
    }

    private void setModel(GraphViewModel value, String transition) {
        setModel(value, transition, 1);
    }

    private void setModel(GraphViewModel value, String transition, int levels) {
        model = value == null ? new GraphViewModel(List.of(), List.of()) : value;
        runScript("setGraph(" + modelJson(model) + ", '" + transition + "', " + levels + ")");
    }

    /** Recalculate the canvas after a hidden parent (notably a tab) becomes visible. */
    public void refresh() {
        runScript("resizeGraph()");
    }

    public void onSelectionChanged(Consumer<Set<String>> listener) {
        selectionListener = listener == null ? ignored -> { } : listener;
    }

    public void onActivated(Consumer<String> listener) {
        activationListener = listener == null ? ignored -> { } : listener;
    }

    public void onDisclosure(Consumer<String> listener) {
        disclosureListener = listener == null ? ignored -> { } : listener;
    }

    @Override public void close() {
        closed = true;
        engine = null;
        bridge = null;
        // Do not force WebEngine.load(null) here. The enclosing disposed JFXPanel owns
        // the WebView and releases it; forcing another page load races that disposal
        // against JavaFX renderer shutdown.
    }

    private void initializeFx(JFXPanel fxHost) {
        WebView web = new WebView();
        web.setContextMenuEnabled(!diagram);
        WebEngine pageEngine = web.getEngine();
        engine = pageEngine;
        pageEngine.getLoadWorker().stateProperty().addListener((ignored, oldState, state) -> {
            if (state == javafx.concurrent.Worker.State.SUCCEEDED) {
                // close() clears the shared engine before asking JavaFX to unload the
                // page. That unload can itself finish with SUCCEEDED. A late callback
                // belongs to the closed view and must neither dereference the cleared
                // field nor install a new bridge into it.
                if (closed || engine != pageEngine) return;
                JSObject window = (JSObject) pageEngine.executeScript("window");
                bridge = new Bridge();
                window.setMember("graphBridge", bridge);
                pageEngine.executeScript("setGraph(" + modelJson(model) + ")");
            }
        });
        pageEngine.loadContent(page(diagram));
        fxHost.setScene(new Scene(web));
    }

    private JButton button(String label, String script) {
        JButton button = new JButton(label);
        button.addActionListener(event -> runScript(script));
        return button;
    }

    private void runScript(String script) {
        if (closed) return;
        WebEngine current = engine;
        if (current != null) Platform.runLater(() -> {
            if (closed || engine != current) return;
            try { current.executeScript(script); }
            catch (RuntimeException failure) { message("Graph action failed: " + failure.getMessage()); }
        });
    }

    private void message(String value) {
        SwingUtilities.invokeLater(() -> status.setText(value == null ? "" : value));
    }

    /** Public because JavaScript calls this object through the JavaFX bridge. */
    public final class Bridge {
        public void selection(String json) {
            try {
                @SuppressWarnings("unchecked") List<String> ids = JSON.readValue(json, List.class);
                Set<String> selected = Set.copyOf(ids);
                SwingUtilities.invokeLater(() -> selectionListener.accept(selected));
            } catch (IOException failure) { message("Could not read graph selection."); }
        }
        public void open(String id) {
            model.nodes().stream().filter(node -> node.id().equals(id)).findFirst().ifPresent(node -> {
                SwingUtilities.invokeLater(() -> {
                    activationListener.accept(id);
                    if (node.link() != null) {
                        message("Opening " + id + " in the browser.");
                        BrowserLauncher.open(node.link().toString());
                    } else message(id + " has no source link.");
                });
            });
        }
        public void message(String value) { InteractiveGraphView.this.message(value); }
        public void inspect(String id) {
            SwingUtilities.invokeLater(() -> {
                if (!closed) activationListener.accept(id);
            });
        }
        public void toggle(String id) {
            SwingUtilities.invokeLater(() -> {
                if (!closed) disclosureListener.accept(id);
            });
        }
    }

    static String modelJson(GraphViewModel model) {
        List<Map<String, Object>> nodes = model.nodes().stream().map(node -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("id", node.id()); data.put("label", node.label());
            data.put("link", node.link() == null ? "" : node.link().toString());
            data.put("level", node.level()); data.put("state", node.state().name().toLowerCase());
            data.put("details", node.details());
            data.put("disclosure", node.disclosure().name().toLowerCase(Locale.ROOT));
            return Map.<String, Object>of("data", data, "classes", data.get("state"));
        }).toList();
        List<Map<String, Object>> edges = model.edges().stream().map(edge -> Map.<String, Object>of("data",
                Map.of("id", edge.id(), "source", edge.sourceId(), "target", edge.targetId(),
                        "label", edge.label(), "directed", edge.directed(),
                        "kind", edge.kind().name().toLowerCase(Locale.ROOT)))).toList();
        try { return JSON.writeValueAsString(Map.of("nodes", nodes, "edges", edges)); }
        catch (JsonProcessingException impossible) { throw new IllegalArgumentException(impossible); }
    }

    static String page() {
        return page(false);
    }

    private static String page(boolean diagram) {
        return PAGE.replace("__DIAGRAM__", Boolean.toString(diagram))
                .replace("__CYTOSCAPE__", resource(CYTOSCAPE)).replace("__HTML_LABEL__", resource(HTML_LABEL));
    }

    private static String resource(String path) {
        try (InputStream input = InteractiveGraphView.class.getResourceAsStream(path)) {
            if (input == null) throw new IllegalStateException("Missing graph resource " + path);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8).replace("</script>", "<\\/script>");
        } catch (IOException failure) { throw new IllegalStateException("Cannot load graph resource " + path, failure); }
    }

    private static final String PAGE = """
        <!doctype html><html><head><meta charset="UTF-8"><style>
        html,body,#cy{width:100%;height:100%;margin:0;overflow:hidden;font:13px sans-serif;background:#f7f8fa}
        body{display:flex;flex-direction:column}#cy{flex:1;min-height:0}
        #edge-key:not([hidden]){display:flex;flex-wrap:wrap;gap:6px 18px;padding:7px 12px;border-top:1px solid #dfe4ec}
        .edge-key-item{display:inline-flex;align-items:center;gap:6px;color:#243750}.edge-key-swatch{width:17px;border-top:3px solid currentColor}
        .node-card{box-sizing:border-box;min-width:145px;max-width:220px;padding:8px 10px;border:2px solid #8795aa;border-radius:10px;background:#e8eef8;text-align:center;box-shadow:0 1px 3px #0002;pointer-events:auto}
        .node-card.frontier{background:#fff2cc;border-color:#c59a28}.node-card.expanded{background:#dcefe2;border-color:#4e9567}.node-card.unavailable{background:#f7dddd;border-color:#b65e5e}
        .node-label{font-weight:600;overflow-wrap:anywhere}.node-link{display:inline-block;margin-top:3px;color:#1d5fa7;text-decoration:underline}.node-details{margin-top:3px;color:#596579;font-size:11px}
        .node-disclosure{width:23px;height:23px;margin-right:5px;padding:0;border:1px solid #415d82;border-radius:4px;background:#fff;color:#193e70;font:700 16px sans-serif;line-height:1;cursor:pointer}
        .node-disclosure:hover,.node-disclosure:focus-visible{background:#d6e5fc;outline:2px solid #194bb9;outline-offset:1px}
        </style><script>__CYTOSCAPE__</script><script>__HTML_LABEL__</script></head><body><div id="cy"></div>
        <div id="edge-key" role="group" aria-label="Arrow colors" hidden></div><script>
        // JavaFX WebKit differs from the Canvas contract here: lineTo() on an empty
        // path does not establish the first point, and closePath() then throws from
        // WCPathImpl. Cytoscape polygon arrows deliberately start with lineTo().
        // Normalize that one browser difference before the renderer sees a canvas.
        (()=>{const p=CanvasRenderingContext2D.prototype,begin=p.beginPath,move=p.moveTo,line=p.lineTo,arc=p.arc,rect=p.rect,close=p.closePath;
          p.beginPath=function(){this.__graphPathStarted=false;return begin.call(this)};
          p.moveTo=function(x,y){this.__graphPathStarted=true;return move.call(this,x,y)};
          p.lineTo=function(x,y){if(!this.__graphPathStarted){this.__graphPathStarted=true;return move.call(this,x,y)}return line.call(this,x,y)};
          p.arc=function(){this.__graphPathStarted=true;return arc.apply(this,arguments)};
          p.rect=function(){this.__graphPathStarted=true;return rect.apply(this,arguments)};
          p.closePath=function(){if(this.__graphPathStarted)return close.call(this)};
        })();
        const diagram=__DIAGRAM__;
        const edgeKinds={
          contribution:{label:'Datasource contribution',color:'#194bb9',style:'solid'},
          field:{label:'Field relationship',color:'#00734d',style:'solid'},
          inheritance:{label:'Inheritance',color:'#a24300',style:'dashed'},
          default:{label:'Other relationship',color:'#657285',style:'dotted'}
        };
        let cy=cytoscape({container:document.getElementById('cy'),elements:[],selectionType:'single',boxSelectionEnabled:true,wheelSensitivity:0.25,style:[
          {selector:'node',style:{'width':165,'height':diagram?40:62,'background-opacity':0,'border-width':0,'label':''}},
          {selector:'node:selected',style:{'overlay-color':'#3478c8','overlay-opacity':0.18,'overlay-padding':8}},
          {selector:'edge',style:{'curve-style':'bezier','width':2,'line-color':edgeKinds.default.color,'target-arrow-color':edgeKinds.default.color,'target-arrow-shape':'triangle','label':'data(label)','font-size':diagram?14:11,'text-wrap':diagram?'wrap':'none','text-max-width':112,'text-background-color':'#f7f8fa','text-background-opacity':1,'text-background-padding':2}},
          ...(diagram?[{selector:'edge',style:{'color':'#243750','font-family':'sans-serif','font-weight':'bold','line-style':edgeKinds.default.style}}]:[]),
          ...Object.entries(edgeKinds).filter(([id])=>id!=='default').map(([id,{color,style}])=>({
            selector:`edge[kind = "${id}"]`,style:{'line-color':color,'target-arrow-color':color,'color':color,'line-style':style}
          })),
          {selector:'.undirected',style:{'target-arrow-shape':'none'}}]});
        const renderer=cy.renderer();
        renderer.path2dEnabled(false);
        if(diagram){
          // JavaFX WebKit can lose offscreen canvas textures when the viewport changes.
          // Draw diagram edges and their text directly with Cytoscape's own painter. These are
          // renderer internals of the pinned Cytoscape 3.33.1 (CYTOSCAPE above): recheck on upgrade.
          renderer.drawLayeredElements=renderer.drawElements;
          renderer.drawCachedElements=renderer.drawElements;
        }
        const esc=s=>String(s??'').replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',"'":'&#39;'}[c]));
        const details=d=>Object.entries(d.details||{}).map(([k,v])=>`<span><b>${esc(k)}:</b> ${esc(v)}</span>`).join(' · ');
        function captionDetails(d){
          const record=d.link?`<a class="node-link" data-node="${esc(d.id)}" href="#" onclick="selectNode(event,this.dataset.node);graphBridge.open(this.dataset.node);return false">${esc(d.id)}</a>`:`<div>${esc(d.id)}</div>`;
          return record+`<div class="node-details">${details(d)}</div>`;
        }
        function disclosure(d){
          if(!diagram||d.disclosure==='none')return '';
          const expanded=d.disclosure==='expanded',label=(expanded?'Collapse ':'Expand ')+esc(d.label);
          return `<button type="button" class="node-disclosure" data-node="${esc(d.id)}" title="${label}" aria-label="${label}" aria-expanded="${expanded}" onclick="event.stopPropagation();graphBridge.toggle(this.dataset.node)">${expanded?'−':'+'}</button>`;
        }
        // A diagram card owns the press. If Cytoscape activates the node on mousedown,
        // the label plugin replaces the card before mouseup and WebKit drops the click.
        const cardPress=diagram?' onmousedown="event.stopPropagation()"':'';
        cy.nodeHtmlLabel([{query:'node',tpl:d=>`<div class="node-card ${esc(d.state)}" data-node="${esc(d.id)}"${cardPress} onclick="selectNode(event,this.dataset.node)"><div class="node-label">${disclosure(d)}${esc(d.label)}</div>${diagram?'':captionDetails(d)}</div>`}],{enablePointerEvents:true});
        function layoutGraph(kind){let options={animate:false,fit:false,padding:35};switch(kind){
          case'radial':Object.assign(options,{name:'breadthfirst',directed:true,circle:true,spacingFactor:1.25});break;
          case'circle':Object.assign(options,{name:'circle',spacingFactor:1.15});break;
          case'concentric':Object.assign(options,{name:'concentric',concentric:n=>-Number(n.data('level')||0),levelWidth:()=>1,minNodeSpacing:35});break;
          case'grid':Object.assign(options,{name:'grid',avoidOverlap:true,avoidOverlapPadding:20});break;
          case'cose':Object.assign(options,{name:'cose',randomize:true,nodeRepulsion:()=>900000,idealEdgeLength:()=>120,componentSpacing:80,numIter:1200});break;
          case'random':Object.assign(options,{name:'random'});break;
          default:Object.assign(options,{name:'breadthfirst',directed:true,spacingFactor:1.35});kind='hierarchy';
        }cy.layout(options).run();resizeGraph();graphBridge.message(`Applied ${kind} layout to ${cy.nodes(':visible').length} node(s).`)}
        function fitGraph(){cy.fit(cy.elements(':visible'),Math.min(35,cy.width()/8,cy.height()/8))}
        const viewportHistory=[];
        let viewportToRestore;
        let resizePending=false;
        function resizeGraph(){
          if(resizePending)return;
          resizePending=true;
          requestAnimationFrame(()=>{
            resizePending=false;
            cy.resize();
            if(viewportToRestore){
              cy.viewport(viewportToRestore);
              viewportToRestore=undefined;
            }else fitGraph();
            if(diagram)cy.forceRender();
          });
        }
        window.addEventListener('resize',resizeGraph);
        function zoomGraph(f){cy.zoom({level:cy.zoom()*f,renderedPosition:{x:cy.width()/2,y:cy.height()/2}})}
        function layoutDiagram(){
          const columns=new Map(),positions=Object.create(null);
          cy.nodes().forEach(n=>{const level=Number(n.data('level')||0);if(!columns.has(level))columns.set(level,[]);columns.get(level).push(n.id())});
          columns.forEach((ids,level)=>{
            const spacing=level===0?160:Math.max(64,360/Math.max(1,ids.length-1));
            ids.forEach((id,row)=>positions[id]={x:level*264,y:(row-(ids.length-1)/2)*spacing});
          });
          cy.layout({name:'preset',positions,fit:false}).run();
          resizeGraph();
        }
        function updateEdgeKey(edges){
          const kinds=new Set(edges.map(edge=>edge.data.kind));
          const key=document.getElementById('edge-key');
          key.hidden=!Array.from(kinds).some(kind=>kind!=='default');
          key.innerHTML=key.hidden?'':Object.entries(edgeKinds).filter(([id])=>kinds.has(id)).map(([,entry])=>
            `<span class="edge-key-item"><span class="edge-key-swatch" style="color:${entry.color};border-top-style:${entry.style}" aria-hidden="true"></span>${entry.label}</span>`).join('');
        }
        function setGraph(model,transition='reset',levels=1){
          if(transition==='reset')viewportHistory.length=0;
          if(transition==='push')viewportHistory.push({zoom:cy.zoom(),pan:{...cy.pan()}});
          if(transition==='pop')viewportHistory.splice(Math.max(0,viewportHistory.length-levels+1));
          viewportToRestore=transition==='pop'?viewportHistory.pop():undefined;
          cy.elements().remove();
          cy.add(model.nodes);
          cy.add(model.edges.map(e=>{if(!e.data.directed)e.classes='undirected';return e}));
          updateEdgeKey(model.edges);
          if(diagram)layoutDiagram();else layoutGraph('hierarchy');
          graphBridge.message(`${model.nodes.length} node(s), ${model.edges.length} relation(s)`);
        }
        function selectNode(event,id){event.stopPropagation();let node=cy.getElementById(id),extend=event.metaKey||event.ctrlKey||event.shiftKey;if(!extend)cy.nodes().unselect();if(extend&&node.selected())node.unselect();else node.select();if(diagram)graphBridge.inspect(id)}
        function selectedIds(){return cy.nodes(':selected').map(n=>n.id())}function descendants(root){let level=Number(root.data('level')),found=cy.collection(),pending=root.neighborhood('node'),seen=new Set([root.id()]);while(pending.length){let next=cy.collection();pending.forEach(n=>{if(seen.has(n.id()))return;seen.add(n.id());if(Number(n.data('level'))>level){found=found.union(n);next=next.union(n.neighborhood('node'))}});pending=next}return found}
        function collapseSelected(){let roots=cy.nodes(':selected');if(!roots.length){graphBridge.message('Select one or more nodes to collapse.');return}let hidden=cy.collection();roots.forEach(n=>hidden=hidden.union(descendants(n)));hidden.hide();graphBridge.message(`Collapsed ${hidden.length} deeper node(s).`);fitGraph()}
        function expandSelected(){let roots=cy.nodes(':selected');if(!roots.length){graphBridge.message('Select one or more nodes to expand.');return}let shown=cy.collection();roots.forEach(n=>shown=shown.union(descendants(n)));shown.show();graphBridge.message(`Expanded ${shown.length} deeper node(s).`);fitGraph()}
        function openSelected(){let ids=selectedIds();if(ids.length!==1){graphBridge.message('Select exactly one node to open its link.');return}graphBridge.open(ids[0])}
        cy.on('select unselect','node',()=>graphBridge.selection(JSON.stringify(selectedIds())));
        if(diagram){
          cy.on('tap','edge',e=>graphBridge.inspect(e.target.id()));
        }else{
          cy.on('cxttap','node',e=>{let n=e.target,hidden=descendants(n).filter(':hidden');n.select();if(hidden.length)expandSelected();else collapseSelected()});
        }
        window.setGraph=setGraph;window.selectNode=selectNode;window.layoutGraph=layoutGraph;window.fitGraph=fitGraph;window.resizeGraph=resizeGraph;window.zoomGraph=zoomGraph;window.collapseSelected=collapseSelected;window.expandSelected=expandSelected;window.openSelected=openSelected;
        </script></body></html>
        """;
}
