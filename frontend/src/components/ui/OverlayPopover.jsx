import { Popover } from 'react-aria-components';

/** Keep portals in the native top layer, outside the dialog's scrolling box.
 * React Aria owns positioning, collision detection, focus and dismissal. */
export function OverlayPopover({ UNSTABLE_portalContainer: container, ...props }) {
  return <Popover {...props} UNSTABLE_portalContainer={
    container?.querySelector('[data-modal-overlay-root]') || container
  } />;
}
