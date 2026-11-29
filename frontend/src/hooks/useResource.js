import { useCallback, useEffect, useState } from 'react';
import { errorMessage } from '../utils/formatters';
import { subscribeLiveRefresh } from '../utils/liveRefresh';

// Hook dùng chung cho tài khoản/hoàn tiền/ưu đãi: { data, loading, error, reload }.
// key nhận diện tài nguyên; revision tăng khi reload; useCallback ở caller giữ load ổn định để effect không chạy vòng.
// Refresh từ realtime/polling; cleanup hủy request và đăng ký refresh khi đổi key hoặc unmount.
export function useResource(load, key, pollMs = 5000) {
  const [revision, setRevision] = useState(0);
  const reload = useCallback(() => setRevision((value) => value + 1), []);
  const [state, setState] = useState(null);

  useEffect(() => {
    const controller = new AbortController();
    const refresh = () => load(controller.signal)
      .then((data) => {
        if (!controller.signal.aborted) setState({ key, revision, data });
      })
      .catch((error) => {
        // Lỗi refresh nền giữ dữ liệu tốt gần nhất; lỗi lần tải đầu được lưu để UI hiện nút Thử lại.
        if (!controller.signal.aborted) setState(previous => previous && previous.key === key && previous.revision === revision && previous.data !== undefined
          ? previous : { key, revision, error: errorMessage(error) });
      });
    const stop = subscribeLiveRefresh(refresh, pollMs, true);
    return () => { controller.abort(); stop(); };
  }, [load, key, revision, pollMs]);

  const current = state && state.key === key ? state : null;
  const loading = !current || current.revision !== revision;
  return {
    data: current?.data,
    error: loading ? undefined : current.error,
    loading,
    reload,
  };
}

export default useResource;
