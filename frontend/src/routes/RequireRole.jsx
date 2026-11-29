import { Navigate, useLocation, useNavigate } from 'react-router-dom';
import { F1Dialog } from '../components/F1Feedback';
import { messages } from '../api/f1Rules';
import { useAuth } from '../hooks/useAuth';

export function RequireAuth({ children }) {
  const location = useLocation();
  const { user } = useAuth();
  if (!user) {
    return <Navigate to="/login" state={{ returnTo: location.pathname + location.search }} replace />;
  }
  return children;
}

// Guard FE: chưa login → /login; sai role → thông báo; Owner chưa chọn địa điểm → workspace chọn sân.
// Guard giúp điều hướng, không bảo vệ API: người dùng vẫn có thể tự gửi HTTP, BE phải kiểm lại quyền.
export function RequireRole({ roles, selectedVenue = false, children }) {
  const location = useLocation();
  const navigate = useNavigate();
  const { user, selectedLocationId, roleHome } = useAuth();
  if (!user) {
    return <Navigate to="/login" state={{ returnTo: location.pathname + location.search }} replace />;
  }
  if (roles && !roles.includes(user.role_code)) {
    return <F1Dialog message={messages.permission} onClose={() => navigate(roleHome[user.role_code] ?? '/', { replace: true })} />;
  }
  if (selectedVenue && user.role_code === 'owner' && !selectedLocationId) {
    return <Navigate to="/owner/workspace" replace />;
  }
  return children;
}
