import {useEffect, useRef, useState} from "react";
import {
    Background,
    Controls,
    ReactFlow,
    useReactFlow,
    type Edge,
    type Node,
} from "@xyflow/react";
import dagre from "@dagrejs/dagre";
import "@xyflow/react/dist/style.css";

type GraphNodeData = {
    label: string;
    kind: string;
    expanded: boolean;
};

type GraphResponse = {
    nodes: {
        id: string;
        label: string;
        kind: string;
        expanded: boolean;
    }[];
    edges: {
        id: string;
        source: string;
        target: string;
        label: string;
    }[];
};

type GraphState = {
    nodes: Node<GraphNodeData>[];
    edges: Edge[];
};

const NODE_WIDTH = 220;
const NODE_HEIGHT = 64;

async function getGraph(url: string): Promise<GraphResponse> {
    const response = await fetch(url);

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return (await response.json()) as GraphResponse;
}

function toFlowNode(node: GraphResponse["nodes"][number]): Node<GraphNodeData> {
    return {
        id: node.id,
        className: `graph-node graph-node-${node.kind.toLowerCase()}`,
        position: {x: 0, y: 0},
        data: {
            label: node.label,
            kind: node.kind,
            expanded: node.expanded,
        },
    };
}

function toFlowEdge(edge: GraphResponse["edges"][number]): Edge {
    return {
        id: edge.id,
        source: edge.source,
        target: edge.target,
        type: "smoothstep",
        label: edge.label,
    };
}

function layoutGraph(nodes: Node<GraphNodeData>[], edges: Edge[]): GraphState {
    const graph = new dagre.graphlib.Graph();

    graph.setDefaultEdgeLabel(() => ({}));
    graph.setGraph({
        rankdir: "LR",
        nodesep: 60,
        ranksep: 140,
        edgesep: 40,
        marginx: 30,
        marginy: 30,
    });

    for (const node of nodes) {
        graph.setNode(node.id, {
            width: NODE_WIDTH,
            height: NODE_HEIGHT,
        });
    }

    for (const edge of edges) {
        graph.setEdge(edge.source, edge.target);
    }

    dagre.layout(graph);

    const positionedNodes = nodes.map((node) => {
        const position = graph.node(node.id);

        return {
            ...node,
            position: {
                x: position.x - NODE_WIDTH / 2,
                y: position.y - NODE_HEIGHT / 2,
            },
        };
    });

    return {nodes: positionedNodes, edges};
}

/** Refit the view when expansion adds nodes or edges. */
function FitGraph({nodeCount, edgeCount}: {
    nodeCount: number;
    edgeCount: number;
}) {
    const {fitView} = useReactFlow();

    useEffect(() => {
        if (nodeCount > 0) {
            void fitView({duration: 250, padding: 0.2});
        }
    }, [nodeCount, edgeCount, fitView]);

    return null;
}

export default function ArchitectureGraph({
                                              projectId,
                                              scanId,
                                          }: {
    projectId: string;
    scanId: string;
}) {
    const [graphState, setGraphState] = useState<GraphState>({
        nodes: [],
        edges: [],
    });
    const [error, setError] = useState("");
    const expandedIds = useRef(new Set<string>());

    const baseUrl =
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}/graph`;

    useEffect(() => {
        let cancelled = false;

        async function loadInitialGraph() {
            try {
                setError("");
                expandedIds.current.clear();

                const result = await getGraph(baseUrl);
                if (cancelled) return;

                setGraphState(
                    layoutGraph(
                        result.nodes.map(toFlowNode),
                        result.edges.map(toFlowEdge),
                    ),
                );
            } catch (e) {
                if (!cancelled) {
                    setError(e instanceof Error ? e.message : "Could not load graph");
                }
            }
        }

        void loadInitialGraph();

        return () => {
            cancelled = true;
        };
    }, [baseUrl]);

    async function expandNode(node: Node<GraphNodeData>) {
        if (expandedIds.current.has(node.id)) return;

        if (
            node.data.kind !== "PACKAGE" &&
            node.data.kind !== "TYPE" &&
            node.data.kind !== "METHOD"
        ) {
            return;
        }

        expandedIds.current.add(node.id);
        setError("");

        try {
            const url =
                `${baseUrl}/nodes/${encodeURIComponent(node.data.kind)}` +
                `/${encodeURIComponent(node.id)}/children`;

            const result = await getGraph(url);

            setGraphState((current) => {
                const knownNodeIds = new Set(current.nodes.map((item) => item.id));

                const addedNodes = result.nodes
                    .filter((child) => !knownNodeIds.has(child.id))
                    .map(toFlowNode);

                const mergedNodes = current.nodes
                    .map((item) =>
                        item.id === node.id
                            ? {...item, data: {...item.data, expanded: true}}
                            : item,
                    )
                    .concat(addedNodes);

                const knownEdgeIds = new Set(current.edges.map((edge) => edge.id));

                const addedEdges = result.edges
                    .filter((edge) => !knownEdgeIds.has(edge.id))
                    .map(toFlowEdge);

                const mergedEdges = [...current.edges, ...addedEdges];

                return layoutGraph(mergedNodes, mergedEdges);
            });
        } catch (e) {
            expandedIds.current.delete(node.id);
            setError(e instanceof Error ? e.message : "Could not expand node");
        }
    }

    return (
        <section>
            {error && <p role="alert">{error}</p>}

            <div style={{height: "70vh", border: "1px solid #d8dee8"}}>
                <ReactFlow
                    nodes={graphState.nodes}
                    edges={graphState.edges}
                    onNodeClick={(_, node) => void expandNode(node)}
                    fitView
                >
                    <Background/>
                    <Controls/>
                    <FitGraph
                        nodeCount={graphState.nodes.length}
                        edgeCount={graphState.edges.length}
                    />
                </ReactFlow>
            </div>

            <p>Click a package or type box to expand it.</p>
        </section>
    );
}