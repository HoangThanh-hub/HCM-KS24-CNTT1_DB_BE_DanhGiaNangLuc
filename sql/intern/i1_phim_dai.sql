SELECT title, genre, duration_min
FROM movies
WHERE genre IN ('DRAMA', 'COMEDY')
  AND duration_min >= 100
ORDER BY duration_min DESC, title ASC;
