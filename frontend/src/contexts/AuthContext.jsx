import { useMemo, useSyncExternalStore } from 'react';
import {
  AUTH_ACTIONS,
  AuthContext,
  getAuthSnapshot,
  subscribeToAuth,
} from './authContextStore';

// useSyncExternalStore nối React với session lưu ngoài React (storage + sự kiện bms-auth-change).
// Khi snapshot đổi, Provider cấp user/token/actions mới cho các component gọi useAuth().
export function AuthProvider({ children }) {
  const snapshot = useSyncExternalStore(subscribeToAuth, getAuthSnapshot);

  const value = useMemo(
    () => ({
      ...snapshot,
      ...AUTH_ACTIONS,
    }),
    [snapshot]
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export default AuthProvider;
