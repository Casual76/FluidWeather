"""weather-fondo.png: la testata vera della Home e, sotto, lo stesso cielo disegnato da solo.

componi.py <cartella degli scatti> <cartella di uscita>
"""
import os, sys
exec(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'png.py')).read())
scatti, uscita = sys.argv[1], sys.argv[2]
os.makedirs(uscita, exist_ok=True)
home, cielo = read(scatti + '/home-intera.png'), read(scatti + '/home-cielo.png')
# Ai lati, fin dove non arriva l'ombra della barra, i due cieli devono essere uguali al pixel: se no il fondo non e' quello dell'app.
assert all(home[2][y][x * 3:x * 3 + 3] == cielo[2][y][x * 3:x * 3 + 3] for y in range(0, 2600) for x in (4, 20, 40, 1410, 1436)), 'cieli diversi'
write(uscita + '/weather-fondo.png', home[0], [home[2][y] if y < 1145 else cielo[2][y] for y in range(home[1])])
