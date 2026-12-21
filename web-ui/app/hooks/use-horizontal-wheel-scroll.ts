import * as React from "react";

/**
 * 让横向滚动的容器响应竖向滚轮：鼠标悬停时滚轮上下滚动变成左右滚动。
 * 触控板的横向手势照常处理；滚到头时不拦截，让外层继续竖向滚动。
 */
export function useHorizontalWheelScroll<T extends HTMLElement>() {
  const ref = React.useRef<T>(null);

  React.useEffect(() => {
    const element = ref.current;
    if (!element) return;

    const handleWheel = (event: WheelEvent) => {
      if (event.ctrlKey || event.shiftKey) return;
      if (Math.abs(event.deltaY) <= Math.abs(event.deltaX)) return;
      if (element.scrollWidth <= element.clientWidth) return;

      const delta =
        event.deltaMode === WheelEvent.DOM_DELTA_LINE ? event.deltaY * 16 : event.deltaY;
      const maxScrollLeft = element.scrollWidth - element.clientWidth;
      const canScroll = delta < 0 ? element.scrollLeft > 0 : element.scrollLeft < maxScrollLeft - 1;
      if (!canScroll) return;

      event.preventDefault();
      element.scrollLeft += delta;
    };

    // React 的 onWheel 是 passive 的，没法 preventDefault
    element.addEventListener("wheel", handleWheel, { passive: false });
    return () => element.removeEventListener("wheel", handleWheel);
  }, []);

  return ref;
}
