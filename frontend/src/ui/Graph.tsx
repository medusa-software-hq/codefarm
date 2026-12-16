import '@xyflow/react/style.css';
import dagre from '@dagrejs/dagre';
import {
  Background,
  Controls,
  type Edge,
  Handle,
  MarkerType,
  type Node,
  type NodeProps,
  Position,
  ReactFlow,
  ReactFlowProvider,
  useEdgesState,
  useNodesState,
  useReactFlow,
} from '@xyflow/react';
import { useEffect, useMemo, useState } from 'react';
import { type Cycle, isEditable } from '../api.ts';
import { statusOf as taskStatus } from './model.ts';

const nodeWidth = 220;

const nodeHeight = 64;

/** How long the graph waits to fit itself to its view, in milliseconds, once that changed. */
const fitDelay = 100;

type TaskNodeData = {
  readonly title: string;
  readonly label: string;
  readonly tone: string;
  /** Whether it can be connected to other tasks, showing its handles. */
  readonly editable: boolean;
};

type TaskFlowNode = Node<TaskNodeData, 'task'>;

/** A dependency: the task [target] builds on the published work of the task [source]. */
export type Dependency = { readonly source: string; readonly target: string };

/** A task of the graph: its title, and how it stands. */
function TaskNodeView({ data, selected }: NodeProps<TaskFlowNode>) {
  return (
    <div className={`graph-node${selected ? ' selected' : ''}${data.editable ? '' : ' frozen'}`}>
      <Handle type="target" position={Position.Left} />
      <div className="graph-node-title" title={data.title}>
        {data.title}
      </div>
      <div className="graph-node-status">
        <span className={`state-dot ${data.tone}`} />
        {data.label}
      </div>
      <Handle type="source" position={Position.Right} />
    </div>
  );
}

const nodeTypes = { task: TaskNodeView };

/** Lays the cycle's tasks out left to right, each after the tasks it depends on. */
function layout(cycle: Cycle): { nodes: TaskFlowNode[]; edges: Edge[] } {
  const editable = isEditable(cycle.state);
  const graph = new dagre.graphlib.Graph();
  graph.setGraph({ rankdir: 'LR', nodesep: 32, ranksep: 72 });
  graph.setDefaultEdgeLabel(() => ({}));
  for (const task of cycle.tasks) {
    graph.setNode(task.id, { width: nodeWidth, height: nodeHeight });
  }
  const edges: Edge[] = cycle.tasks.flatMap((task) =>
    task.dependsOn.map((dependency) => ({
      id: `${dependency}->${task.id}`,
      source: dependency,
      target: task.id,
      deletable: editable,
      markerEnd: { type: MarkerType.ArrowClosed },
    })),
  );
  for (const edge of edges) {
    graph.setEdge(edge.source, edge.target);
  }
  dagre.layout(graph);

  const nodes = cycle.tasks.map((task): TaskFlowNode => {
    const { x, y } = graph.node(task.id);
    return {
      id: task.id,
      type: 'task',
      position: { x: x - nodeWidth / 2, y: y - nodeHeight / 2 },
      data: { title: task.title, ...taskStatus(task.stage, task.state, cycle.state), editable },
      draggable: false,
      deletable: false,
      connectable: editable,
    };
  });
  return { nodes, edges };
}

type GraphProps = {
  readonly cycle: Cycle;
  readonly selectedId: string | null;
  /** Whether the side panel is open beside it, leaving it less room. */
  readonly panelOpen: boolean;
  readonly onSelect: (id: string | null) => void;
  readonly onConnect: (dependency: Dependency) => void;
  readonly onDisconnect: (dependencies: readonly Dependency[]) => void;
};

/**
 * The cycle's tasks as a graph, its edges from each task to those that depend on it. While its
 * graph can change, dragging from a task's right handle to another makes that one depend on it, and selecting
 * an edge and pressing Backspace removes it.
 */
export function Graph(props: GraphProps) {
  return (
    <ReactFlowProvider>
      <Flow {...props} />
    </ReactFlowProvider>
  );
}

function Flow({ cycle, selectedId, panelOpen, onSelect, onConnect, onDisconnect }: GraphProps) {
  const editable = isEditable(cycle.state);
  const laidOut = useMemo(() => layout(cycle), [cycle]);
  // Starts with the laid-out graph, so the first paint is already fitted, not in a corner
  const [nodes, setNodes, onNodesChange] = useNodesState<TaskFlowNode>(laidOut.nodes);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>(laidOut.edges);
  const { fitView } = useReactFlow();
  const [fitted, setFitted] = useState(false);

  useEffect(() => {
    setNodes(laidOut.nodes.map((node) => ({ ...node, selected: node.id === selectedId })));
  }, [laidOut, selectedId, setNodes]);

  useEffect(() => {
    // Keeps the edge selected, if it still is one
    setEdges((current) => {
      const selected = new Set(current.filter((edge) => edge.selected).map((edge) => edge.id));
      return laidOut.edges.map((edge) => ({ ...edge, selected: selected.has(edge.id) }));
    });
  }, [laidOut, setEdges]);

  // Shows the whole graph as tasks come and go, and the side panel opens or closes
  const shape = cycle.tasks.map((task) => task.id).join();
  useEffect(() => {
    // Once the flow has measured its new size
    const timer = setTimeout(
      () =>
        void fitView({ padding: 0.2, maxZoom: 1, duration: fitted ? 200 : 0 }).then(() =>
          setFitted(true),
        ),
      // The first fit needs no wait: the flow measured itself when it mounted
      fitted ? fitDelay : 0,
    );
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [shape, panelOpen, fitView]);

  return (
    <ReactFlow
      nodes={nodes}
      edges={edges}
      nodeTypes={nodeTypes}
      onNodesChange={onNodesChange}
      onEdgesChange={onEdgesChange}
      onNodeClick={(_, node) => onSelect(node.id)}
      onPaneClick={() => onSelect(null)}
      onConnect={({ source, target }) => onConnect({ source, target })}
      isValidConnection={({ source, target }) =>
        source !== target &&
        !edges.some((edge) => edge.source === source && edge.target === target) &&
        // Refuses an edge that would close a loop, so it can't be drawn rather than failing after
        !reaches(edges, target, source)
      }
      onEdgesDelete={(deleted) =>
        onDisconnect(deleted.map(({ source, target }) => ({ source, target })))
      }
      nodesConnectable={editable}
      edgesFocusable={editable}
      deleteKeyCode={editable ? ['Backspace', 'Delete'] : null}
      minZoom={0.25}
      fitView
      fitViewOptions={{ padding: 0.2, maxZoom: 1 }}
      // Hidden until fitted, so it never shows at the wrong place and then jumps
      style={{ opacity: fitted ? 1 : 0 }}
    >
      <Background />
      <Controls showInteractive={false} />
    </ReactFlow>
  );
}

/** Whether [to] can be reached from [from] along [edges]. */
function reaches(edges: readonly Edge[], from: string, to: string): boolean {
  const seen = new Set<string>();
  const next = [from];
  while (next.length > 0) {
    const node = next.pop()!;
    if (node === to) {
      return true;
    }
    if (!seen.has(node)) {
      seen.add(node);
      next.push(...edges.filter((edge) => edge.source === node).map((edge) => edge.target));
    }
  }
  return false;
}
