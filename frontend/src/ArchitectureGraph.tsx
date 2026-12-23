import {useEffect, useRef, useState} from "react";
import dagre from "@dagrejs/dagre";
import "@xyflow/react/dist/style.css";
import {authFetch} from "./auth";

import {
    Background,
    Controls,
    ReactFlow,
    useReactFlow,
    type Edge,
    type Node,
} from "@xyflow/react";

type GraphNodeMetadata = {
    kind?: string;
    name?: string;
    typeKind?: string;
    methodKind?: string;
    signature?: string;
    qualifiedName?: string;
    imports?: string[];
    typeCount?: number;
    methodCount?: number;
    sourceFileCount?: number;
    typeCounts?: Record<string, number>;
    detection?: string;
    moduleType?: string;
    namedInterfaces?: string[];
    allowedDependencies?: string[];
    dependencies?: string[];
    violations?: string[];
    packageCount?: number;
};

type GraphNodeData = {
    label: string;
    kind: string;
    expanded: boolean;
    metadata: GraphNodeMetadata;
};

type GraphResponse = {
    nodes: {
        id: string;
        label: string;
        kind: string;
        expanded: boolean;
        metadata: GraphNodeMetadata;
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

type ImpactItem = {
    id: string;
    name: string;
    kind: string;
    relation: string;
};

type ImpactResponse = {
    directCount: number;
    indirectCount: number;
    riskLevel: "LOW" | "MEDIUM" | "HIGH";
    directImpacts: ImpactItem[];
};

type CallItem = {
    methodId: string;
    methodName: string;
    typeName: string;
    signature: string;
};

type CallHierarchyResponse = {
    calls: CallItem[];
    calledBy: CallItem[];
};

type CouplingMetricsResponse = {
    nodeId: string;
    nodeKind: string;
    afferentCoupling: number;
    efferentCoupling: number;
    instability: number;
};

const NODE_WIDTH = 220;
const NODE_HEIGHT = 64;

async function getGraph(url: string): Promise<GraphResponse> {
    const response = await authFetch(url);

    if (!response.ok) {
        throw new Error(await response.text());
    }

    return (await response.json()) as GraphResponse;
}


function toFlowNode(
    node: GraphResponse["nodes"][number],
): Node<GraphNodeData> {
    return {
        id: node.id,
        className: `graph-node graph-node-${node.kind.toLowerCase()}`,
        position: {x: 0, y: 0},
        data: {
            label: node.label,
            kind: node.kind,
            expanded: node.expanded,
            metadata: node.metadata ?? {},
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
        labelShowBg: true,
        labelBgPadding: [8, 4],
        labelBgBorderRadius: 4,
        labelBgStyle: {
            fill: "#ffffff",
            fillOpacity: 1,
        },
        markerEnd: {
            type: "arrowclosed",
            width: 18,
            height: 18,
            color: "#64748b",
        },
    };
}

function separateParallelEdges(edges: Edge[]): Edge[] {
    const counts = new Map<string, number>();
    const indexes = new Map<string, number>();

    for (const edge of edges) {
        const pair = `${edge.source}\u0000${edge.target}`;
        counts.set(pair, (counts.get(pair) ?? 0) + 1);
    }

    return edges.map((edge) => {
        const pair = `${edge.source}\u0000${edge.target}`;
        const count = counts.get(pair) ?? 1;

        if (count <= 1) {
            return edge;
        }

        const index = indexes.get(pair) ?? 0;
        indexes.set(pair, index + 1);

        const offset = (index - (count - 1) / 2) * 26;

        return {
            ...edge,
            data: {
                ...edge.data,
                offset,
            },
        };
    });
}

/**
 * Dagre needs a unique edge name for parallel edges. This prevents multiple
 * edges sharing the same node pair from being collapsed into one route.
 */
function layoutGraph(
    nodes: Node<GraphNodeData>[],
    edges: Edge[],
): GraphState {
    const graph = new dagre.graphlib.Graph();

    graph.setDefaultEdgeLabel(() => ({}));
    graph.setGraph({
        rankdir: "LR",
        align: "UL",
        nodesep: 100,
        ranksep: 180,
        edgesep: 80,
        marginx: 40,
        marginy: 40,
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

    return {
        nodes: positionedNodes,
        edges: separateParallelEdges(edges),
    };
}

function FitGraph({
                      nodeCount,
                      edgeCount,
                  }: {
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

type ImportGroup = {
    title: string;
    imports: string[];
};

function categorizeImports(imports: string[]): ImportGroup[] {
    const normalizedImports = [...new Set(imports)]
        .map((importName) => importName.replace(/\.\*$/, ""))
        .filter(Boolean)
        .sort();

    const groups = new Map<string, string[]>();

    const addToGroup = (title: string, importName: string) => {
        const existing = groups.get(title) ?? [];
        existing.push(importName);
        groups.set(title, existing);
    };

    for (const importName of normalizedImports) {
        if (
            importName.startsWith("java.")
            || importName.startsWith("javax.")
            || importName.startsWith("jakarta.")
        ) {
            addToGroup("Java / JDK", importName);
        } else if (importName.startsWith("org.springframework")) {
            addToGroup("Spring Framework", importName);
        } else if (importName.startsWith("com.github.javaparser")) {
            addToGroup("JavaParser", importName);
        } else if (
            importName.startsWith("org.slf4j")
            || importName.startsWith("ch.qos")
        ) {
            addToGroup("Logging", importName);
        } else if (importName.startsWith("com.codearchify")) {
            addToGroup("Application", importName);
        } else {
            const parts = importName.split(".");

            if (parts.length >= 2) {
                addToGroup(`${parts[0]}.${parts[1]}`, importName);
            } else {
                addToGroup("Other", importName);
            }
        }
    }

    return [...groups.entries()]
        .map(([title, groupedImports]) => ({
            title,
            imports: groupedImports,
        }))
        .sort((left, right) => {
            const priority = [
                "Application",
                "Java / JDK",
                "Spring Framework",
                "JavaParser",
                "Logging",
            ];

            const leftIndex = priority.indexOf(left.title);
            const rightIndex = priority.indexOf(right.title);

            if (leftIndex !== -1 || rightIndex !== -1) {
                if (leftIndex === -1) return 1;
                if (rightIndex === -1) return -1;
                return leftIndex - rightIndex;
            }

            return left.title.localeCompare(right.title);
        });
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
    const [selectedNode, setSelectedNode] =
        useState<Node<GraphNodeData> | null>(null);
    const [impact, setImpact] = useState<{
        nodeId: string;
        data: ImpactResponse;
    } | null>(null);
    const [callHierarchy, setCallHierarchy] = useState<{
        nodeId: string;
        data: CallHierarchyResponse;
    } | null>(null);
    const [coupling, setCoupling] = useState<{
        nodeId: string;
        data: CouplingMetricsResponse;
    } | null>(null);
    const expandedIds = useRef(new Set<string>());

    const baseUrl =
        `/api/projects/${encodeURIComponent(projectId)}` +
        `/scans/${encodeURIComponent(scanId)}/graph`;

    useEffect(() => {
        let cancelled = false;

        async function loadInitialGraph() {
            try {
                console.info("[CodeArchify graph] Loading initial graph", {projectId, scanId});
                setError("");
                expandedIds.current.clear();

                const result = await getGraph(baseUrl);
                console.info("[CodeArchify graph] Initial graph received", {
                    projectId,
                    scanId,
                    nodes: result.nodes.length,
                    edges: result.edges.length,
                });

                if (cancelled) return;

                setGraphState(
                    layoutGraph(
                        result.nodes.map(toFlowNode),
                        result.edges.map(toFlowEdge),
                    ),
                );
                console.info("[CodeArchify graph] Initial graph rendered", {
                    projectId,
                    scanId,
                    nodes: result.nodes.length,
                    edges: result.edges.length,
                });
            } catch (e) {
                if (!cancelled) {
                    console.error("[CodeArchify graph] Failed to load or render initial graph", {
                        projectId,
                        scanId,
                        error: e,
                    });
                    setError(
                        e instanceof Error
                            ? e.message
                            : "Could not load graph",
                    );
                }
            }
        }

        void loadInitialGraph();

        return () => {
            cancelled = true;
        };
    }, [baseUrl, projectId, scanId]);

    useEffect(() => {
        if (
            !selectedNode
            || selectedNode.data.kind !== "TYPE"
        ) {
            return;
        }

        let cancelled = false;
        const nodeId = selectedNode.id;
        const url =
            `${baseUrl}/nodes/${encodeURIComponent(selectedNode.data.kind)}` +
            `/${encodeURIComponent(nodeId)}/impact`;

        authFetch(url)
            .then((res) => (res.ok ? res.json() : Promise.reject(new Error("Impact failed"))))
            .then((data: ImpactResponse) => {
                if (!cancelled) {
                    setImpact({nodeId, data});
                }
            })
            .catch(() => {
                // Keep inspector functional even if impact fails
            });

        return () => {
            cancelled = true;
        };
    }, [baseUrl, selectedNode]);

    useEffect(() => {
        if (
            !selectedNode
            || (selectedNode.data.kind !== "PACKAGE" && selectedNode.data.kind !== "TYPE")
        ) {
            return;
        }

        let cancelled = false;
        const nodeId = selectedNode.id;
        const analysisBase = baseUrl.replace(/\/graph$/, "/analysis");

        authFetch(
            `${analysisBase}/coupling` +
            `?nodeKind=${encodeURIComponent(selectedNode.data.kind)}` +
            `&nodeId=${encodeURIComponent(nodeId)}`,
        )
            .then((res) => {
                if (!res.ok) {
                    throw new Error("Failed to load coupling metrics");
                }
                return res.json() as Promise<CouplingMetricsResponse>;
            })
            .then((data) => {
                if (!cancelled) {
                    setCoupling({nodeId, data});
                }
            })
            .catch(() => {
                // Keep inspector functional if coupling metrics fail
            });

        return () => {
            cancelled = true;
        };
    }, [baseUrl, selectedNode]);

    useEffect(() => {
        if (!selectedNode || selectedNode.data.kind !== "METHOD") {
            return;
        }

        let cancelled = false;
        const nodeId = selectedNode.id;
        const url = `${baseUrl}/nodes/METHOD/${encodeURIComponent(nodeId)}/calls`;

        authFetch(url)
            .then((res) => (res.ok ? res.json() : Promise.reject(new Error("Calls failed"))))
            .then((data: CallHierarchyResponse) => {
                if (!cancelled) {
                    setCallHierarchy({nodeId, data});
                }
            })
            .catch(() => {
                // Keep inspector functional even if call hierarchy fails
            });

        return () => {
            cancelled = true;
        };
    }, [baseUrl, selectedNode]);

    useEffect(() => {
        if (
            !selectedNode
            || (selectedNode.data.kind !== "PACKAGE" && selectedNode.data.kind !== "TYPE")
        ) {
            return;
        }

        let cancelled = false;
        const nodeId = selectedNode.id;
        const analysisBase = baseUrl.replace(/\/graph$/, "/analysis");

        authFetch(
            `${analysisBase}/coupling` +
            `?nodeKind=${encodeURIComponent(selectedNode.data.kind)}` +
            `&nodeId=${encodeURIComponent(nodeId)}`,
        )
            .then((res) => {
                if (!res.ok) {
                    throw new Error("Failed to load coupling metrics");
                }
                return res.json() as Promise<CouplingMetricsResponse>;
            })
            .then((data) => {
                if (!cancelled) {
                    setCoupling({nodeId, data});
                }
            })
            .catch(() => {
                // Keep inspector functional if coupling metrics fail
            });

        return () => {
            cancelled = true;
        };
    }, [baseUrl, selectedNode]);

    async function expandNode(node: Node<GraphNodeData>) {
        if (expandedIds.current.has(node.id)) return;

        if (
            node.data.kind !== "PACKAGE" &&
            node.data.kind !== "MODULE" &&
            node.data.kind !== "TYPE"
        ) {
            return;
        }

        expandedIds.current.add(node.id);
        console.info("[CodeArchify graph] Expanding node", {
            projectId,
            scanId,
            kind: node.data.kind,
            nodeId: node.id,
        });
        setError("");

        try {
            const url =
                `${baseUrl}/nodes/${encodeURIComponent(node.data.kind)}` +
                `/${encodeURIComponent(node.id)}/children`;

            const result = await getGraph(url);
            console.info("[CodeArchify graph] Node expansion received", {
                scanId,
                nodeId: node.id,
                nodes: result.nodes.length,
                edges: result.edges.length,
            });

            setGraphState((current) => {
                const knownNodeIds = new Set(
                    current.nodes.map((item) => item.id),
                );

                const addedNodes = result.nodes
                    .filter((child) => !knownNodeIds.has(child.id))
                    .map(toFlowNode);

                const mergedNodes = current.nodes
                    .map((item) =>
                        item.id === node.id
                            ? {
                                ...item,
                                data: {
                                    ...item.data,
                                    expanded: true,
                                },
                            }
                            : item,
                    )
                    .concat(addedNodes);

                const knownEdgeIds = new Set(
                    current.edges.map((edge) => edge.id),
                );

                const addedEdges = result.edges
                    .filter((edge) => !knownEdgeIds.has(edge.id))
                    .map(toFlowEdge);

                const mergedEdges = [
                    ...current.edges,
                    ...addedEdges,
                ];

                return layoutGraph(mergedNodes, mergedEdges);
            });
        } catch (e) {
            expandedIds.current.delete(node.id);
            console.error("[CodeArchify graph] Failed to expand node", {
                scanId,
                nodeId: node.id,
                error: e,
            });
            setError(
                e instanceof Error
                    ? e.message
                    : "Could not expand node",
            );
        }
    }

    const importGroups = categorizeImports(
        selectedNode?.data.metadata.imports ?? [],
    );

    return (
        <section>
            {error && <p role="alert">{error}</p>}

            <div className="architecture-layout">
                <div style={{height: "70vh", border: "1px solid #d8dee8"}}>
                    <ReactFlow
                        nodes={graphState.nodes}
                        edges={graphState.edges}
                        onNodeClick={(_, node) => {
                            setSelectedNode(node);
                            void expandNode(node);
                        }}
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

                <aside className="node-inspector">
                    {selectedNode ? (
                        <>
                            <h3>{selectedNode.data.label}</h3>
                            <span className="inspector-kind">
                                {selectedNode.data.kind === "TYPE"
                                    ? (selectedNode.data.metadata.typeKind
                                        ?? selectedNode.data.metadata.kind
                                        ?? "CLASS")
                                    : selectedNode.data.kind}
                            </span>

                            {selectedNode.data.metadata.qualifiedName && (
                                <p className="mono">
                                    {selectedNode.data.metadata.qualifiedName}
                                </p>
                            )}

                            {selectedNode.data.kind === "MODULE" && (
                                <div className="inspector-section">
                                    <h4>Spring Modulith module</h4>
                                    <p>{selectedNode.data.metadata.moduleType ?? "INFERRED"} · {selectedNode.data.metadata.detection ?? "INFERRED"} boundary · {selectedNode.data.metadata.packageCount ?? 0} packages</p>
                                    <h4>Module dependencies</h4>
                                    {selectedNode.data.metadata.dependencies?.length ? (
                                        <ul>{selectedNode.data.metadata.dependencies.map((name) => <li key={name}>{name}</li>)}</ul>
                                    ) : <p className="muted">No cross-module dependencies found.</p>}
                                    {Boolean(selectedNode.data.metadata.namedInterfaces?.length) && <>
                                        <h4>Named interfaces</h4>
                                        <ul>{selectedNode.data.metadata.namedInterfaces?.map((name) => <li key={name}>{name}</li>)}</ul>
                                    </>}
                                    {Boolean(selectedNode.data.metadata.allowedDependencies?.length) && <>
                                        <h4>Allowed dependencies</h4>
                                        <ul>{selectedNode.data.metadata.allowedDependencies?.map((name) => <li key={name}>{name}</li>)}</ul>
                                    </>}
                                    <h4>Architecture findings</h4>
                                    {selectedNode.data.metadata.violations?.length ? (
                                        <ul className="module-violations">{selectedNode.data.metadata.violations.map((finding) => <li key={finding}>{finding}</li>)}</ul>
                                    ) : <p className="muted">No module violations detected.</p>}
                                </div>
                            )}

                            {(selectedNode.data.kind === "PACKAGE" || selectedNode.data.kind === "TYPE") && <>
                            <h4>Imports</h4>
                            {importGroups.length > 0 ? (
                                <div className="import-groups">
                                    {importGroups.map((group) => (
                                        <details
                                            key={group.title}
                                            className="import-group"
                                        >
                                            <summary>
                                                <span>{group.title}</span>
                                                <span className="import-count">
                                                    {group.imports.length}
                                                </span>
                                            </summary>

                                            <ul>
                                                {group.imports.map((importName) => (
                                                    <li key={importName} className="mono">
                                                        {importName}
                                                    </li>
                                                ))}
                                            </ul>
                                        </details>
                                    ))}
                                </div>
                            ) : (
                                <p className="muted">No imports found.</p>
                            )}
                            </>}

                            {(selectedNode.data.kind === "PACKAGE"
                                || selectedNode.data.kind === "TYPE") && (
                                <div className="inspector-section">
                                    <h4>Coupling &amp; Instability</h4>
                                    {coupling?.nodeId === selectedNode.id ? (
                                        <div className="package-metrics">
                                            <div>
                                                <strong>{coupling.data.afferentCoupling}</strong>
                                                <span>Ca (In)</span>
                                            </div>
                                            <div>
                                                <strong>{coupling.data.efferentCoupling}</strong>
                                                <span>Ce (Out)</span>
                                            </div>
                                            <div>
                                                <strong>{coupling.data.instability.toFixed(2)}</strong>
                                                <span>Instability</span>
                                            </div>
                                        </div>
                                    ) : (
                                        <p className="muted">Calculating metrics…</p>
                                    )}
                                </div>
                            )}

                            {selectedNode.data.kind === "PACKAGE" && (
                                <>
                                    <h4>Package Metrics</h4>
                                    <div className="package-metrics">
                                        <div>
                                            <strong>
                                                {selectedNode.data.metadata.typeCount ?? 0}
                                            </strong>
                                            <span>Types</span>
                                        </div>
                                        <div>
                                            <strong>
                                                {selectedNode.data.metadata.methodCount ?? 0}
                                            </strong>
                                            <span>Methods</span>
                                        </div>
                                        <div>
                                            <strong>
                                                {selectedNode.data.metadata.sourceFileCount ?? 0}
                                            </strong>
                                            <span>Files</span>
                                        </div>
                                    </div>

                                    {Object.keys(
                                        selectedNode.data.metadata.typeCounts ?? {},
                                    ).length > 0 && (
                                        <div className="type-kind-breakdown">
                                            {Object.entries(
                                                selectedNode.data.metadata.typeCounts ?? {},
                                            )
                                                .sort(([left], [right]) =>
                                                    left.localeCompare(right),
                                                )
                                                .map(([kind, count]) => (
                                                    <div key={kind}>
                                                        <span>{kind}</span>
                                                        <strong>{count}</strong>
                                                    </div>
                                                ))}
                                        </div>
                                    )}
                                </>
                            )}

                            {selectedNode.data.kind === "TYPE" && (
                                <>
                                    <h4>Blast Radius</h4>
                                    {impact?.nodeId === selectedNode.id ? (
                                        <div className="blast-radius">
                                            <div className="blast-summary">
                                                <div>
                                                    <strong>{impact.data.directCount}</strong>
                                                    <span>Direct</span>
                                                </div>
                                                <div>
                                                    <strong>{impact.data.indirectCount}</strong>
                                                    <span>Indirect</span>
                                                </div>
                                                <div>
                                                    <span
                                                        className={`count-badge ${
                                                            impact.data.riskLevel === "HIGH"
                                                                ? "badge-danger"
                                                                : impact.data.riskLevel === "MEDIUM"
                                                                    ? "badge-warning"
                                                                    : "badge-success"
                                                        }`}
                                                    >
                                                        {impact.data.riskLevel}
                                                    </span>
                                                    <span>Risk</span>
                                                </div>
                                            </div>

                                            {impact.data.directImpacts.length > 0 ? (
                                                <div className="blast-list">
                                                    {impact.data.directImpacts.map((item) => (
                                                        <div key={item.id} className="blast-item">
                                                            <span className="mono">{item.name}</span>
                                                            <span className="blast-rel">
                                                                {item.relation}
                                                            </span>
                                                        </div>
                                                    ))}
                                                </div>
                                            ) : (
                                                <p className="muted">No direct dependents.</p>
                                            )}
                                        </div>
                                    ) : (
                                        <p className="muted">Calculating impact…</p>
                                    )}
                                </>
                            )}
                            {selectedNode.data.kind === "METHOD" && (
                                <>
                                    <h4>Call Hierarchy</h4>
                                    {callHierarchy?.nodeId === selectedNode.id ? (
                                        <div className="blast-radius">
                                            <div className="blast-summary">
                                                <div>
                                                    <strong>{callHierarchy.data.calls.length}</strong>
                                                    <span>Calls</span>
                                                </div>
                                                <div>
                                                    <strong>{callHierarchy.data.calledBy.length}</strong>
                                                    <span>Called By</span>
                                                </div>
                                            </div>

                                            {callHierarchy.data.calls.length > 0 && (
                                                <>
                                                    <h4>Calls (Forward)</h4>
                                                    <div className="blast-list">
                                                        {callHierarchy.data.calls.map((item) => (
                                                            <div key={item.methodId} className="blast-item">
                                                                <span className="mono">{item.methodName}()</span>
                                                                <span className="blast-rel">{item.typeName}</span>
                                                            </div>
                                                        ))}
                                                    </div>
                                                </>
                                            )}

                                            {callHierarchy.data.calledBy.length > 0 && (
                                                <>
                                                    <h4>Called By (Reverse)</h4>
                                                    <div className="blast-list">
                                                        {callHierarchy.data.calledBy.map((item) => (
                                                            <div key={item.methodId} className="blast-item">
                                                                <span className="mono">{item.methodName}()</span>
                                                                <span className="blast-rel">{item.typeName}</span>
                                                            </div>
                                                        ))}
                                                    </div>
                                                </>
                                            )}

                                            {callHierarchy.data.calls.length === 0
                                                && callHierarchy.data.calledBy.length === 0 && (
                                                <p className="muted">No internal method calls found.</p>
                                            )}
                                        </div>
                                    ) : (
                                        <p className="muted">Loading call hierarchy…</p>
                                    )}
                                </>
                            )}
                        </>
                    ) : (
                        <p className="muted">
                            Select a node to inspect its details.
                        </p>
                    )}
                </aside>
            </div>
        </section>
    );
}