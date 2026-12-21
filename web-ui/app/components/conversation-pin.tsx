import * as React from "react";

import { useStickToBottomContext } from "use-stick-to-bottom";

import { getConversationMessageAnchorId } from "~/components/conversation-quick-jump";
import { ConversationScrollButton } from "~/components/extended/conversation";
import { isNoticeOnly, type MessageDto } from "~/types";

// 置顶的用户消息超过这个高度时只露出底部一截，屏幕留给回复
const PEEK_HEIGHT = 160;
// 置顶时消息上方留的空隙
const TOP_GAP = 16;
// 离底部多远时显示“滚到底部”按钮，与 use-stick-to-bottom 的判定一致
const NEAR_BOTTOM_PX = 70;

/**
 * 要求置顶一条用户消息：
 * - next：发送后，等新的用户消息出现（生成中发送会排队）再置顶它
 * - turn：重新生成时，置顶这条消息所在那一轮的用户消息
 */
export type PinRequest =
  | { seq: number; type: "next"; afterNodeId: string | null }
  | { seq: number; type: "turn"; messageId: string };

export interface PinAnchor {
  seq: number;
  nodeId: string;
  messageId: string;
  /** 用户消息超出露出高度的部分，置顶时滚到视口上面去 */
  extraHeight: number;
}

interface NodeMessage {
  node: { id: string; messages: MessageDto[] };
  message: MessageDto;
}

export function isPinnableMessage(message: MessageDto): boolean {
  return message.role === "user" && !isNoticeOnly(message) && !message.isContextCheckpoint;
}

export function findLastPinnableNodeId(nodes: NodeMessage[]): string | null {
  for (let i = nodes.length - 1; i >= 0; i--) {
    if (isPinnableMessage(nodes[i].message)) return nodes[i].node.id;
  }
  return null;
}

function resolveRequest(nodes: NodeMessage[], request: PinRequest): NodeMessage | null {
  if (request.type === "next") {
    for (let i = nodes.length - 1; i >= 0; i--) {
      if (!isPinnableMessage(nodes[i].message)) continue;
      return nodes[i].node.id === request.afterNodeId ? null : nodes[i];
    }
    return null;
  }
  const index = nodes.findIndex(({ node }) =>
    node.messages.some((message) => message.id === request.messageId),
  );
  for (let i = index; i >= 0; i--) {
    if (isPinnableMessage(nodes[i].message)) return nodes[i];
  }
  return null;
}

/** 把置顶请求解析成具体的用户消息；请求清空（切换会话）时锚点也清掉 */
export function usePinAnchor(nodes: NodeMessage[], request: PinRequest | null): PinAnchor | null {
  const [anchor, setAnchor] = React.useState<PinAnchor | null>(null);

  // layout effect：在浏览器绘制和 ResizeObserver 回调之前定好锚点，避免先往底部滚一下
  React.useLayoutEffect(() => {
    if (!request) {
      setAnchor(null);
      return;
    }
    if (anchor?.seq === request.seq) return;
    const target = resolveRequest(nodes, request);
    if (!target) return;
    const element = document.getElementById(getConversationMessageAnchorId(target.message.id));
    setAnchor({
      seq: request.seq,
      nodeId: target.node.id,
      messageId: target.message.id,
      extraHeight: Math.max(0, (element?.offsetHeight ?? 0) - PEEK_HEIGHT),
    });
  }, [anchor?.seq, nodes, request]);

  return anchor;
}

/**
 * 放在 Conversation 里，处理置顶滚动并显示“滚到底部”按钮。
 *
 * 置顶期间把 use-stick-to-bottom 的“底部”换成锚点位置：回复变长时列表停在锚点不动，
 * 和平时贴底一样由库处理。锚点所在那一轮的最小高度是一屏（见时间线），
 * 回复不够一屏时用户消息也能停在顶部，回复变短时总高度不变，列表不会被往回推。
 * 用户自己滚动后不再置顶，恢复成普通的贴底行为。
 */
export function ConversationPinScroll({ anchor }: { anchor: PinAnchor | null }) {
  const context = useStickToBottomContext();
  const { scrollRef, contentRef, scrollToBottom } = context;
  const pinnedRef = React.useRef<PinAnchor | null>(null);
  const [pinned, setPinned] = React.useState(false);
  const [hasMoreBelow, setHasMoreBelow] = React.useState(false);

  React.useLayoutEffect(() => {
    context.targetScrollTop = (target, { scrollElement }) => {
      const pin = pinnedRef.current;
      if (!pin) return target;
      const element = document.getElementById(getConversationMessageAnchorId(pin.messageId));
      if (!element || !scrollElement.contains(element)) return target;
      const top =
        element.getBoundingClientRect().top -
        scrollElement.getBoundingClientRect().top +
        scrollElement.scrollTop;
      return top + Math.max(0, element.offsetHeight - PEEK_HEIGHT) - TOP_GAP;
    };
  }, [context]);

  React.useLayoutEffect(() => {
    if (!anchor) {
      pinnedRef.current = null;
      setPinned(false);
      return;
    }
    pinnedRef.current = anchor;
    setPinned(true);

    const scrollElement = scrollRef.current;
    if (!scrollElement) return;
    const target = context.targetScrollTop?.(scrollElement.scrollTop, {
      scrollElement,
      contentElement: contentRef.current ?? scrollElement,
    });
    if (target !== undefined && target < scrollElement.scrollTop - 1) {
      // 锚点在上面（重新生成较早的一轮），库只会往下滚，这里自己滚上去
      scrollElement.scrollTo({ top: target, behavior: "smooth" });
    } else {
      void scrollToBottom();
    }
    // 只在锚点变化时滚动
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [anchor]);

  // 用户自己滚动（滚轮、触摸、拖滚动条）后就不再置顶
  React.useEffect(() => {
    const scrollElement = scrollRef.current;
    if (!pinned || !scrollElement) return;
    const unpin = () => {
      pinnedRef.current = null;
      setPinned(false);
    };
    const handlePointerDown = (event: PointerEvent) => {
      if (event.target === scrollElement) unpin();
    };
    scrollElement.addEventListener("wheel", unpin, { passive: true });
    scrollElement.addEventListener("touchmove", unpin, { passive: true });
    scrollElement.addEventListener("pointerdown", handlePointerDown);
    return () => {
      scrollElement.removeEventListener("wheel", unpin);
      scrollElement.removeEventListener("touchmove", unpin);
      scrollElement.removeEventListener("pointerdown", handlePointerDown);
    };
  }, [pinned, scrollRef]);

  // 置顶时库认为已经在“底部”，按钮要按真实底部判断，回复超过一屏时才能跳下去
  React.useEffect(() => {
    const scrollElement = scrollRef.current;
    const contentElement = contentRef.current;
    if (!pinned || !scrollElement || !contentElement) {
      setHasMoreBelow(false);
      return;
    }
    const update = () => {
      const distance =
        scrollElement.scrollHeight - scrollElement.clientHeight - scrollElement.scrollTop;
      setHasMoreBelow(distance > NEAR_BOTTOM_PX);
    };
    update();
    const observer = new ResizeObserver(update);
    observer.observe(contentElement);
    scrollElement.addEventListener("scroll", update, { passive: true });
    return () => {
      observer.disconnect();
      scrollElement.removeEventListener("scroll", update);
    };
  }, [contentRef, pinned, scrollRef]);

  const handleScrollToBottom = React.useCallback(() => {
    pinnedRef.current = null;
    setPinned(false);
    void scrollToBottom();
  }, [scrollToBottom]);

  return (
    <ConversationScrollButton
      visible={pinned ? hasMoreBelow : undefined}
      onClick={handleScrollToBottom}
    />
  );
}
