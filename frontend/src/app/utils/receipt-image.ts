/**
 * Pièce jointe prête à l'envoi (justificatif de la comptabilité, fichier d'une tâche) : une photo (ticket de caisse,
 * facture, tableau blanc) est réduite — plus grand côté
 * `maxSide` pixels — et convertie en JPEG, sur fond blanc ; l'envoi est rapide même en 4G et le fichier reste lisible.
 * Tout autre fichier (PDF, document), ou une image que le navigateur ne sait pas lire, part tel quel : le serveur décide.
 */
export async function shrinkReceipt(file: File, maxSide = 2000, quality = 0.85): Promise<{ blob: Blob; name: string }> {
  if (!file.type.startsWith('image/')) {
    return { blob: file, name: file.name };
  }
  const url = URL.createObjectURL(file);
  try {
    const img = new Image();
    img.src = url;
    await img.decode();
    const scale = Math.min(1, maxSide / Math.max(img.naturalWidth, img.naturalHeight));
    // Déjà petite et dans un format accepté : inutile de la recompresser
    if (scale === 1 && file.size <= 1_000_000 && /^image\/(jpeg|png|webp)$/.test(file.type)) {
      return { blob: file, name: file.name };
    }
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(img.naturalWidth * scale));
    canvas.height = Math.max(1, Math.round(img.naturalHeight * scale));
    const ctx = canvas.getContext('2d');
    if (!ctx) {
      return { blob: file, name: file.name };
    }
    ctx.fillStyle = '#ffffff';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/jpeg', quality));
    return blob ? { blob, name: file.name.replace(/\.[^.]*$/, '') + '.jpg' } : { blob: file, name: file.name };
  } catch {
    return { blob: file, name: file.name };
  } finally {
    URL.revokeObjectURL(url);
  }
}
