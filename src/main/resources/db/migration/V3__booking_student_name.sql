-- Nombre de quien reserva: se guarda al crear la reserva (claim "name" del token)
ALTER TABLE bookings ADD COLUMN student_name VARCHAR(255);

-- Las reservas anteriores lo toman de la tabla de usuarios cuando el correo coincide
UPDATE bookings b SET student_name = u.full_name
FROM app_users u WHERE lower(u.email) = lower(b.student_email);
