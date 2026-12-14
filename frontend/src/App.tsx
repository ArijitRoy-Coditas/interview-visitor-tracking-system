import { Navigate, Route, Routes } from 'react-router-dom';
import AckPage from './pages/AckPage';

export default function App() {
  return (
    <Routes>
      <Route path="/ack/:token" element={<AckPage />} />
      <Route path="*" element={<Navigate to="/login" replace />} />
    </Routes>
  );
}
